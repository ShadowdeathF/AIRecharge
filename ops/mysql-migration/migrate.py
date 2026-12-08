"""Copy a PostgreSQL snapshot to an empty MySQL schema and verify every row."""

from argparse import ArgumentParser
from dataclasses import dataclass, field
from datetime import timezone
from decimal import Decimal
from hashlib import sha256
import os
import sys
from uuid import UUID

import psycopg
import pymysql


TARGET_TYPES = {
    "uuid": {"char"},
    "bool": {"bit", "tinyint"},
    "bytea": {"blob", "mediumblob", "longblob", "tinyblob", "varbinary"},
    "numeric": {"decimal"},
    "date": {"date"},
    "timestamp": {"datetime", "timestamp"},
    "timestamptz": {"datetime", "timestamp"},
    "int2": {"smallint", "mediumint", "int", "bigint", "tinyint"},
    "int4": {"smallint", "mediumint", "int", "bigint"},
    "int8": {"int", "bigint"},
    "varchar": {"varchar", "text", "mediumtext", "longtext", "tinytext", "enum"},
    "bpchar": {"char", "varchar", "text", "mediumtext", "longtext"},
    "text": {"varchar", "text", "mediumtext", "longtext", "tinytext", "enum"},
}
TEXT_TYPES = {"uuid", "varchar", "bpchar", "text"}


class MigrationError(Exception):
    pass


@dataclass
class Table:
    columns: dict = field(default_factory=dict)
    key: tuple = ()


def pg_name(value):
    return '"' + value.replace('"', '""') + '"'


def mysql_name(value):
    return "`" + value.replace("`", "``") + "`"


def qualified(quote, schema, name):
    return f"{quote(schema)}.{quote(name)}"


def source_tables(pg, schema):
    tables = {}
    for name, kind, inherited in pg.execute("""
        SELECT c.relname, c.relkind, EXISTS (
            SELECT 1 FROM pg_inherits WHERE inhrelid = c.oid OR inhparent = c.oid
        )
        FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
        WHERE n.nspname = %s AND c.relkind IN ('r', 'p', 'f')
        ORDER BY c.relname
    """, (schema,)):
        if kind != "r" or inherited:
            raise MigrationError(f"{name}: source must be a regular, non-inherited table")
        tables[name] = Table()
    for name, column, type_name in pg.execute("""
        SELECT c.relname, a.attname, t.typname
        FROM pg_attribute a JOIN pg_class c ON c.oid = a.attrelid
        JOIN pg_namespace n ON n.oid = c.relnamespace JOIN pg_type t ON t.oid = a.atttypid
        WHERE n.nspname = %s AND c.relkind = 'r' AND a.attnum > 0 AND NOT a.attisdropped
        ORDER BY c.relname, a.attnum
    """, (schema,)):
        tables[name].columns[column] = type_name
    for name, key in pg.execute("""
        SELECT c.relname, array_agg(a.attname::text ORDER BY k.seq)
        FROM pg_constraint p JOIN pg_class c ON c.oid = p.conrelid
        JOIN pg_namespace n ON n.oid = c.relnamespace
        CROSS JOIN LATERAL unnest(p.conkey) WITH ORDINALITY AS k(num, seq)
        JOIN pg_attribute a ON a.attrelid = p.conrelid AND a.attnum = k.num
        WHERE n.nspname = %s AND p.contype = 'p'
        GROUP BY c.relname
    """, (schema,)):
        tables[name].key = tuple(key)
    return tables


def target_tables(cursor, database):
    cursor.execute("""
        SELECT TABLE_NAME, ENGINE FROM information_schema.TABLES
        WHERE TABLE_SCHEMA = %s AND TABLE_TYPE = 'BASE TABLE'
        ORDER BY TABLE_NAME
    """, (database,))
    tables = {}
    for name, engine in cursor.fetchall():
        if engine != "InnoDB":
            raise MigrationError(f"{name}: target table must use InnoDB")
        tables[name] = Table()
    cursor.execute("""
        SELECT TABLE_NAME, COLUMN_NAME, DATA_TYPE, COLUMN_TYPE, CHARACTER_MAXIMUM_LENGTH, EXTRA
        FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = %s
        ORDER BY TABLE_NAME, ORDINAL_POSITION
    """, (database,))
    for name, column, type_name, type_definition, length, extra in cursor.fetchall():
        if name in tables:
            tables[name].columns[column] = (type_name, type_definition, length, extra)
    cursor.execute("""
        SELECT TABLE_NAME, COLUMN_NAME FROM information_schema.KEY_COLUMN_USAGE
        WHERE TABLE_SCHEMA = %s AND CONSTRAINT_NAME = 'PRIMARY'
        ORDER BY TABLE_NAME, ORDINAL_POSITION
    """, (database,))
    for name, column in cursor.fetchall():
        tables[name].key += (column,)
    cursor.execute("""
        SELECT TRIGGER_NAME FROM information_schema.TRIGGERS
        WHERE TRIGGER_SCHEMA = %s LIMIT 1
    """, (database,))
    if cursor.fetchone():
        raise MigrationError("target schema contains triggers")
    return tables


def match_schema(pg, schema, source, target):
    if not source or not target:
        raise MigrationError("the source and the initialized target must both contain tables")
    matching = {}
    for name, table in source.items():
        relation = qualified(pg_name, schema, name)
        if name not in target:
            if pg.execute(f"SELECT 1 FROM {relation} LIMIT 1").fetchone():
                raise MigrationError(f"{name}: populated source table is missing from target")
            print(f"{name}: empty source-only table")
            continue
        destination = target[name]
        if not table.key or table.key != destination.key:
            raise MigrationError(f"{name}: source and target must share the same primary key")
        columns = {}
        for column, source_type in table.columns.items():
            if column not in destination.columns:
                if pg.execute(f"SELECT 1 FROM {relation} WHERE {pg_name(column)} IS NOT NULL LIMIT 1").fetchone():
                    raise MigrationError(f"{name}.{column}: populated source column is missing from target")
                print(f"{name}.{column}: source-only column has no values")
                continue
            target_type, definition, length, extra = destination.columns[column]
            if (target_type not in TARGET_TYPES.get(source_type, ())
                    or (source_type == "uuid" and length != 36)
                    or (target_type == "bit" and definition != "bit(1)")
                    or "VIRTUAL GENERATED" in extra or "STORED GENERATED" in extra):
                raise MigrationError(f"{name}.{column}: unsupported mapping from {source_type} to {definition}")
            columns[column] = source_type
        matching[name] = Table(columns, table.key)
    return matching


def source_foreign_keys(pg, schema):
    return pg.execute("""
        SELECT child.relname, pn.nspname, parent.relname,
            array_agg(ca.attname::text ORDER BY pair.seq),
            array_agg(pa.attname::text ORDER BY pair.seq)
        FROM pg_constraint f
        JOIN pg_class child ON child.oid = f.conrelid
        JOIN pg_namespace cn ON cn.oid = child.relnamespace
        JOIN pg_class parent ON parent.oid = f.confrelid
        JOIN pg_namespace pn ON pn.oid = parent.relnamespace
        CROSS JOIN LATERAL unnest(f.conkey, f.confkey) WITH ORDINALITY AS pair(cn, pn, seq)
        JOIN pg_attribute ca ON ca.attrelid = child.oid AND ca.attnum = pair.cn
        JOIN pg_attribute pa ON pa.attrelid = parent.oid AND pa.attnum = pair.pn
        WHERE f.contype = 'f' AND cn.nspname = %s
        GROUP BY f.oid, child.relname, pn.nspname, parent.relname
    """, (schema,)).fetchall()


def target_foreign_keys(cursor, database):
    cursor.execute("""
        SELECT CONSTRAINT_NAME, TABLE_NAME, COLUMN_NAME, REFERENCED_TABLE_SCHEMA,
            REFERENCED_TABLE_NAME, REFERENCED_COLUMN_NAME
        FROM information_schema.KEY_COLUMN_USAGE
        WHERE TABLE_SCHEMA = %s AND REFERENCED_TABLE_NAME IS NOT NULL
        ORDER BY TABLE_NAME, CONSTRAINT_NAME, ORDINAL_POSITION
    """, (database,))
    constraints = {}
    for name, child, column, schema, parent, reference in cursor.fetchall():
        columns, references = constraints.setdefault((child, name, schema, parent), ([], []))
        columns.append(column)
        references.append(reference)
    return [(child, schema, parent, cols, refs)
            for (child, _, schema, parent), (cols, refs) in constraints.items()]


def verify_foreign_keys(cursor, database, source_schema, matching, source_keys, target_keys):
    relations = set()
    for child, parent_schema, parent, columns, references in source_keys:
        if child not in matching or any(col not in matching[child].columns for col in columns):
            # The unmapped source table or referencing column has already been checked for non-null data.
            continue
        if parent_schema != source_schema or parent not in matching:
            raise MigrationError(f"{child}: foreign key refers to an unmapped table {parent}")
        if any(ref not in matching[parent].columns for ref in references):
            raise MigrationError(f"{child}: foreign key refers to an unmapped column in {parent}")
        relations.add((child, parent, tuple(columns), tuple(references)))
    for child, parent_schema, parent, columns, references in target_keys:
        if parent_schema != database:
            raise MigrationError(f"{child}: foreign key refers outside the target schema")
        relations.add((child, parent, tuple(columns), tuple(references)))
    for child, parent, columns, references in sorted(relations):
        non_null = " AND ".join(f"c.{mysql_name(col)} IS NOT NULL" for col in columns)
        links = " AND ".join(
            f"c.{mysql_name(col)} = p.{mysql_name(ref)}" for col, ref in zip(columns, references, strict=True)
        )
        child_table = qualified(mysql_name, database, child)
        parent_table = qualified(mysql_name, database, parent)
        cursor.execute(f"""
            SELECT 1 FROM {child_table} c
            WHERE {non_null} AND NOT EXISTS (SELECT 1 FROM {parent_table} p WHERE {links})
            LIMIT 1
        """)
        if cursor.fetchone():
            raise MigrationError(f"{child}: broken foreign key to {parent} ({', '.join(columns)})")


def copy_value(value, kind):
    if value is None:
        return None
    if kind == "uuid":
        return str(value)
    if kind == "timestamptz":
        return value.astimezone(timezone.utc).replace(tzinfo=None)
    if kind == "bool":
        return int(value)
    return value


def hash_row(digest, row, kinds):
    for value, kind in zip(row, kinds, strict=True):
        if value is None:
            digest.update(b"\x00")
            continue
        if kind == "bool" and isinstance(value, bytes):
            value = int.from_bytes(value, "big")
        if kind == "bytea":
            value = bytes(value)
        elif isinstance(value, Decimal):
            # Preserve arbitrary precision while ignoring padding added by the target scale.
            formatted = format(value, "f")
            value = (formatted.rstrip("0").rstrip(".") if "." in formatted else formatted).encode()
            if value == b"-0":
                value = b"0"
        elif kind == "uuid":
            if str(UUID(str(value))) != str(value):
                raise MigrationError("target contains a non-canonical UUID")
            value = str(value).encode()
        else:
            value = str(value).encode("utf-8")
        digest.update(b"\x01")
        digest.update(len(value).to_bytes(8, "big"))
        digest.update(value)


def compare_table(pg, mysql, schema, database, name, table, write):
    source = qualified(pg_name, schema, name)
    target = qualified(mysql_name, database, name)
    source_columns = ", ".join(map(pg_name, table.columns))
    target_columns = ", ".join(map(mysql_name, table.columns))
    source_order = ", ".join(
        pg_name(c) + (' COLLATE "C"' if table.columns[c] in TEXT_TYPES - {"uuid"} else "")
        for c in table.key
    )
    target_order = ", ".join(
        f"CAST({mysql_name(c)} AS BINARY)" if table.columns[c] in TEXT_TYPES else mysql_name(c)
        for c in table.key
    )
    kinds = tuple(table.columns.values())
    batch_size = 1 if "bytea" in kinds else 100
    params = ", ".join(["%s"] * len(kinds))
    insert = f"INSERT INTO {target} ({target_columns}) VALUES ({params})"
    source_hash, target_hash = sha256(), sha256()
    source_count = target_count = 0
    with pg.cursor("orion_migration_rows") as rows, mysql.cursor() as writer:
        rows.execute(f"SELECT {source_columns} FROM {source} ORDER BY {source_order}")
        while batch := rows.fetchmany(batch_size):
            converted = [tuple(copy_value(v, k) for v, k in zip(row, kinds, strict=True)) for row in batch]
            for row in converted:
                hash_row(source_hash, row, kinds)
            if write:
                writer.executemany(insert, converted)
                if writer.warning_count:
                    raise MigrationError("target reported a warning while inserting rows")
            source_count += len(batch)
    with mysql.cursor(pymysql.cursors.SSCursor) as rows:
        rows.execute(f"SELECT {target_columns} FROM {target} ORDER BY {target_order}")
        for row in rows:
            hash_row(target_hash, row, kinds)
            target_count += 1
    if source_count != target_count or source_hash.digest() != target_hash.digest():
        raise MigrationError(f"row count or content differs (source {source_count}, target {target_count})")
    print(f"{name}: verified {source_count} rows")


def migrate(pg, mysql, schema, database, write):
    pg.execute("SET TRANSACTION ISOLATION LEVEL REPEATABLE READ READ ONLY")
    pg.execute("SET LOCAL TIME ZONE 'UTC'")
    pg.execute("SET LOCAL row_security = off")
    with mysql.cursor() as cursor:
        cursor.execute("SET SESSION TRANSACTION ISOLATION LEVEL REPEATABLE READ")
        cursor.execute("SET SESSION time_zone = '+00:00'")
        if write:
            lock_name = "orion_migrate_" + sha256(database.encode()).hexdigest()[:48]
            cursor.execute("SELECT GET_LOCK(%s, 0)", (lock_name,))
            if cursor.fetchone() != (1,):
                raise MigrationError("another migration holds the target database lock")
            cursor.execute("""
                SET SESSION sql_mode = CONCAT_WS(',', NULLIF(@@SESSION.sql_mode, ''), 'STRICT_ALL_TABLES')
            """)
            cursor.execute("SET SESSION FOREIGN_KEY_CHECKS = 0")
            cursor.execute("START TRANSACTION")
        else:
            cursor.execute("START TRANSACTION WITH CONSISTENT SNAPSHOT, READ ONLY")
        source = source_tables(pg, schema)
        target = target_tables(cursor, database)
        matching = match_schema(pg, schema, source, target)
        for name in target:
            if write or name not in matching:
                table = qualified(mysql_name, database, name)
                lock = " FOR UPDATE" if write else ""
                cursor.execute(f"SELECT 1 FROM {table} LIMIT 1{lock}")
                if cursor.fetchone():
                    raise MigrationError(f"{name}: target table is not empty")
        for name, table in matching.items():
            try:
                compare_table(pg, mysql, schema, database, name, table, write)
            except (MigrationError, psycopg.Error, pymysql.MySQLError, ValueError) as exc:
                raise MigrationError(f"{name}: {diagnostic(exc)}") from exc
        verify_foreign_keys(cursor, database, schema, matching,
                            source_foreign_keys(pg, schema), target_foreign_keys(cursor, database))
    if write:
        mysql.commit()
        print("Copy committed after verifying all tables and foreign keys.")
    else:
        print("All tables and foreign keys verified.")


def diagnostic(exc):
    # Database error strings can contain row values or connection details.
    if isinstance(exc, MigrationError):
        return str(exc)
    if isinstance(exc, psycopg.Error):
        return f"PostgreSQL {type(exc).__name__} (SQLSTATE {exc.sqlstate or 'unavailable'})"
    if isinstance(exc, pymysql.MySQLError):
        code = exc.args[0] if exc.args and isinstance(exc.args[0], int) else "unavailable"
        return f"MySQL {type(exc).__name__} (code {code})"
    return type(exc).__name__


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["copy", "verify"])
    parser.add_argument("--source-schema", default="public")
    parser.add_argument("--target-database", required=True)
    parser.add_argument("--confirm-empty-target")
    args = parser.parse_args()
    write = args.command == "copy"
    if write and args.confirm_empty_target != args.target_database:
        parser.error("copy requires --confirm-empty-target with the exact target database name")

    dsn = os.environ.get("ORION_MIGRATION_PG_DSN")
    username = os.environ.get("ORION_MIGRATION_MYSQL_USER")
    if not dsn or not username:
        parser.error("set ORION_MIGRATION_PG_DSN and ORION_MIGRATION_MYSQL_USER")

    options = {
        "host": os.environ.get("ORION_MIGRATION_MYSQL_HOST", "127.0.0.1"),
        "user": username,
        "password": os.environ.get("ORION_MIGRATION_MYSQL_PASSWORD", ""),
        "database": args.target_database,
        "charset": "utf8mb4",
        "binary_prefix": True,
        "autocommit": True,
    }
    if ca := os.environ.get("ORION_MIGRATION_MYSQL_SSL_CA"):
        options.update(ssl_ca=ca, ssl_verify_cert=True, ssl_verify_identity=True)
    try:
        options["port"] = int(os.environ.get("ORION_MIGRATION_MYSQL_PORT", "3306"))
        with psycopg.connect(dsn) as pg, pymysql.connect(**options) as mysql:
            migrate(pg, mysql, args.source_schema, args.target_database, write)
        return 0
    except (MigrationError, psycopg.Error, pymysql.MySQLError, ValueError) as exc:
        print(f"Migration failed. {diagnostic(exc)}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
