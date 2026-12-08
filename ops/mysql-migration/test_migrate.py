"""Integration tests. Require disposable PostgreSQL and MySQL test instances."""

import os
from pathlib import Path
import subprocess
import sys
import unittest
from datetime import datetime
from decimal import Decimal
from uuid import uuid4

import psycopg
import pymysql


PG_DSN = os.environ.get("ORION_TEST_PG_DSN")
MYSQL_USER = os.environ.get("ORION_TEST_MYSQL_USER")


@unittest.skipUnless(PG_DSN and MYSQL_USER, "configure disposable test database instances")
class MigrationTest(unittest.TestCase):
    def setUp(self):
        self.name = "orion_migrate_test_" + uuid4().hex[:12]
        self.mysql_options = {
            "host": os.environ.get("ORION_TEST_MYSQL_HOST", "127.0.0.1"),
            "port": int(os.environ.get("ORION_TEST_MYSQL_PORT", "3306")),
            "user": MYSQL_USER,
            "password": os.environ.get("ORION_TEST_MYSQL_PASSWORD", ""),
            "autocommit": True,
        }
        with psycopg.connect(PG_DSN, autocommit=True) as pg:
            pg.execute(f'CREATE SCHEMA "{self.name}"')
        self.addCleanup(self.drop_source)
        with pymysql.connect(**self.mysql_options) as mysql, mysql.cursor() as cursor:
            cursor.execute(f"CREATE DATABASE `{self.name}` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin")
        self.addCleanup(self.drop_target)
        self.pg = psycopg.connect(PG_DSN, autocommit=True)
        self.addCleanup(self.pg.close)
        self.pg.execute(f'SET search_path TO "{self.name}"')
        self.mysql = pymysql.connect(**self.mysql_options, database=self.name)
        self.addCleanup(self.mysql.close)

    def drop_source(self):
        with psycopg.connect(PG_DSN, autocommit=True) as pg:
            pg.execute(f'DROP SCHEMA "{self.name}" CASCADE')

    def drop_target(self):
        with pymysql.connect(**self.mysql_options) as mysql, mysql.cursor() as cursor:
            cursor.execute(f"DROP DATABASE `{self.name}`")

    def migrate(self, command):
        env = dict(os.environ, ORION_MIGRATION_PG_DSN=PG_DSN,
                   ORION_MIGRATION_MYSQL_HOST=self.mysql_options["host"],
                   ORION_MIGRATION_MYSQL_PORT=str(self.mysql_options["port"]),
                   ORION_MIGRATION_MYSQL_USER=MYSQL_USER,
                   ORION_MIGRATION_MYSQL_PASSWORD=self.mysql_options["password"])
        args = [sys.executable, str(Path(__file__).with_name("migrate.py")), command,
                "--source-schema", self.name, "--target-database", self.name]
        if command == "copy":
            args += ["--confirm-empty-target", self.name]
        return subprocess.run(args, capture_output=True, text=True, encoding="utf-8", env=env, timeout=30)

    def test_copies_content_preserves_precision_and_verifies_foreign_key_cycle(self):
        self.pg.execute("CREATE TABLE users (id uuid PRIMARY KEY, order_id uuid, name text)")
        self.pg.execute("""
            CREATE TABLE orders (id uuid PRIMARY KEY, user_id uuid REFERENCES users(id),
                total numeric(18,6), paid boolean, created_at timestamp(6),
                verified_at timestamptz, invoice bytea)
        """)
        self.pg.execute("ALTER TABLE users ADD FOREIGN KEY (order_id) REFERENCES orders(id)")
        user_id = "10000000-0000-4000-b000-000000000000"
        order_id = "90000000-0000-4000-a000-000000000000"
        self.pg.execute("INSERT INTO users VALUES (%s, NULL, %s)", (user_id, "同一个用户🙂"))
        invoice = b"%PDF-\x00\xff"
        self.pg.execute("""
            INSERT INTO orders VALUES (%s, %s, 999999999999.000001, true, '2026-12-08 23:00:03.123456',
                '2026-12-08 23:00:03.123456+08', %s)
        """, (order_id, user_id, invoice))
        self.pg.execute("UPDATE users SET order_id=%s", (order_id,))
        with self.mysql.cursor() as cursor:
            cursor.execute("CREATE TABLE users (id CHAR(36) PRIMARY KEY, order_id CHAR(36), name TEXT)")
            cursor.execute("""
                CREATE TABLE orders (id CHAR(36) PRIMARY KEY, user_id CHAR(36), total DECIMAL(18,6),
                    paid BIT(1), created_at DATETIME(6), verified_at DATETIME(6), invoice LONGBLOB,
                    FOREIGN KEY (user_id) REFERENCES users(id))
            """)
            cursor.execute("ALTER TABLE users ADD FOREIGN KEY (order_id) REFERENCES orders(id)")
        result = self.migrate("copy")
        self.assertEqual(0, result.returncode, result.stderr)
        with self.mysql.cursor() as cursor:
            cursor.execute("SELECT id, user_id, total, paid, created_at, verified_at, invoice FROM orders")
            self.assertEqual((order_id, user_id, Decimal("999999999999.000001"), b"\x01",
                              datetime(2026, 12, 8, 23, 0, 3, 123456),
                              datetime(2026, 12, 8, 15, 0, 3, 123456), invoice), cursor.fetchone())
        result = self.migrate("verify")
        self.assertEqual(0, result.returncode, result.stderr)
        result = self.migrate("copy")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("is not empty", result.stderr)
        with self.mysql.cursor() as cursor:
            cursor.execute("UPDATE orders SET total=total-0.000001")
        result = self.migrate("verify")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("orders", result.stderr)

    def test_refuses_populated_source_only_column(self):
        self.pg.execute("CREATE TABLE users (id uuid PRIMARY KEY, legacy_role text)")
        self.pg.execute("INSERT INTO users VALUES ('10000000-0000-4000-b000-000000000000', 'LEGACY')")
        with self.mysql.cursor() as cursor:
            cursor.execute("CREATE TABLE users (id CHAR(36) PRIMARY KEY)")
        result = self.migrate("copy")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("users.legacy_role", result.stderr)
        with self.mysql.cursor() as cursor:
            cursor.execute("SELECT COUNT(*) FROM users")
            self.assertEqual((0,), cursor.fetchone())

    def test_rolls_back_if_target_decimal_would_round(self):
        self.pg.execute("CREATE TABLE users (id uuid PRIMARY KEY)")
        self.pg.execute("INSERT INTO users VALUES ('10000000-0000-4000-b000-000000000000')")
        self.pg.execute("CREATE TABLE wallet (id uuid PRIMARY KEY, balance numeric(12,4))")
        self.pg.execute("INSERT INTO wallet VALUES ('90000000-0000-4000-a000-000000000000', 42.0123)")
        with self.mysql.cursor() as cursor:
            cursor.execute("CREATE TABLE users (id CHAR(36) PRIMARY KEY)")
            cursor.execute("CREATE TABLE wallet (id CHAR(36) PRIMARY KEY, balance DECIMAL(12,2))")
        result = self.migrate("copy")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("wallet", result.stderr)
        with self.mysql.cursor() as cursor:
            cursor.execute("SELECT COUNT(*) FROM users")
            self.assertEqual((0,), cursor.fetchone())
            cursor.execute("SELECT COUNT(*) FROM wallet")
            self.assertEqual((0,), cursor.fetchone())

    def test_rolls_back_if_source_foreign_key_has_existing_orphans(self):
        self.pg.execute("CREATE TABLE users (id uuid PRIMARY KEY)")
        self.pg.execute("CREATE TABLE orders (id uuid PRIMARY KEY, user_id uuid NOT NULL)")
        self.pg.execute("""
            INSERT INTO orders VALUES ('10000000-0000-4000-b000-000000000000',
                '90000000-0000-4000-a000-000000000000')
        """)
        self.pg.execute("ALTER TABLE orders ADD FOREIGN KEY (user_id) REFERENCES users(id) NOT VALID")
        with self.mysql.cursor() as cursor:
            cursor.execute("CREATE TABLE users (id CHAR(36) PRIMARY KEY)")
            cursor.execute("CREATE TABLE orders (id CHAR(36) PRIMARY KEY, user_id CHAR(36) NOT NULL)")
        result = self.migrate("copy")
        self.assertNotEqual(0, result.returncode)
        self.assertIn("broken foreign key to users", result.stderr)
        with self.mysql.cursor() as cursor:
            cursor.execute("SELECT COUNT(*) FROM orders")
            self.assertEqual((0,), cursor.fetchone())


if __name__ == "__main__":
    unittest.main()
