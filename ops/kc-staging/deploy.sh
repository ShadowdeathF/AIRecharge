#!/usr/bin/env bash
set -euo pipefail
umask 077

fail() {
  printf '%s\n' "$*" >&2
  exit 1
}

[[ $# -eq 0 ]] || fail 'Usage: sudo bash ops/deploy.sh'
[[ $(id -u) -eq 0 ]] || fail 'Run with sudo so only the container users can read their mounted secrets.'
[[ $(uname -m) == x86_64 ]] || fail 'This deployment bundle requires x86_64 Linux.'

ops="$(cd -- "$(dirname -- "$0")" && pwd -P)"
bundle="$(dirname -- "$ops")"
project="${STAGING_PROJECT:-orion-kc-mysql}"
port="${STAGING_PORT:-13919}"
[[ "$project" =~ ^orion-kc-mysql(-[a-z0-9][a-z0-9-]*)?$ ]] || fail 'Invalid isolated Compose project name.'
[[ "$port" =~ ^[1-9][0-9]{0,4}$ && "$port" -le 65535 ]] || fail 'Invalid loopback port.'
export STAGING_PORT="$port"
export STAGING_ORIGIN="${STAGING_ORIGIN:-http://127.0.0.1:$port}"
export STAGING_PAYMENT_MOCK_ENABLED="${STAGING_PAYMENT_MOCK_ENABLED:-false}"
[[ "$STAGING_PAYMENT_MOCK_ENABLED" == false || "$STAGING_PAYMENT_MOCK_ENABLED" == true ]] ||
  fail 'STAGING_PAYMENT_MOCK_ENABLED must be true or false.'

for command in docker openssl curl flock sha256sum; do
  command -v "$command" >/dev/null || fail "Required command unavailable: $command"
done

exec 9>"$ops/.deploy.lock"
flock 9
(cd "$bundle" && sha256sum --check --strict --quiet SHA256SUMS)

image_keys=(STAGING_WEB_IMAGE STAGING_API_IMAGE STAGING_KC_IMAGE STAGING_MYSQL_IMAGE STAGING_NGINX_IMAGE)
declare -A expected_ids=()
while read -r key image image_id extra; do
  case "$key" in
    STAGING_WEB_IMAGE|STAGING_API_IMAGE|STAGING_KC_IMAGE|STAGING_MYSQL_IMAGE|STAGING_NGINX_IMAGE) ;;
    *) fail 'Unknown key in image-lock.txt.' ;;
  esac
  [[ -z "$extra" && -z "${expected_ids[$key]:-}" &&
     "$image" =~ ^[a-z0-9][a-z0-9._:/@-]+$ && "$image_id" =~ ^sha256:[a-f0-9]{64}$ ]] ||
    fail 'Invalid entry in image-lock.txt.'
  expected_ids[$key]="$image_id"
  printf -v "$key" '%s' "$image"
  export "$key"
done < "$bundle/image-lock.txt"

for key in "${image_keys[@]}"; do
  [[ -n "${expected_ids[$key]:-}" ]] || fail "Image lock is missing $key."
done

images_match() {
  local key actual
  for key in "${image_keys[@]}"; do
    actual="$(docker image inspect --format '{{.Id}} {{.Os}}/{{.Architecture}}' "${!key}" 2>/dev/null)" ||
      return 1
    [[ "$actual" == "${expected_ids[$key]} linux/amd64" ]] || return 1
  done
}

if ! images_match; then
  docker image load --input "$bundle/images.tar.gz"
  images_match || fail 'Loaded images do not match the verified Linux/amd64 image IDs.'
fi

if [[ ! -e "$ops/secrets" ]]; then
  for volume in mysql kc-ledger uploads; do
    if docker volume inspect "${project}_$volume" >/dev/null 2>&1; then
      fail "Restore the original secrets for the existing $project volumes before proceeding."
    fi
  done

  mysql_owner="$(docker run --rm --pull never --network none --entrypoint sh "$STAGING_MYSQL_IMAGE" \
    -c 'printf "%s:%s\n" "$(id -u mysql)" "$(id -g mysql)"')"
  [[ "$mysql_owner" =~ ^[1-9][0-9]*:[1-9][0-9]*$ ]] || fail 'Could not identify the MySQL container user.'
  pending="$(mktemp -d "$ops/.secrets.XXXXXXXX")"
  trap 'rm -rf -- "$pending"' EXIT
  install -d -m 0700 -o 1000 -g 1000 "$pending/kc"
  install -d -m 0700 -o 1000 -g 1000 "$pending/keygen"
  install -d -m 0700 "$pending/mysql"
  db_password="$(openssl rand -hex 32)"
  openssl rand -hex 32 > "$pending/mysql/root-password"
  printf '%s\n' "$db_password" > "$pending/mysql/app-password"
  {
    printf '%s\n' '[client]' 'user=orion_stage' 'host=127.0.0.1' 'protocol=tcp' \
      'database=orion_stage' 'default-character-set=utf8mb4'
    printf 'password=%s\n' "$db_password"
  } > "$pending/mysql/client.cnf"
  chmod 0400 "$pending/mysql/"*
  chown -R "$mysql_owner" "$pending/mysql"
  {
    printf 'DB_PASSWORD=%s\n' "$db_password"
    printf 'JWT_SECRET=%s\n' "$(openssl rand -hex 64)"
    printf '%s\n' 'KC_MERCHANT_ID=orion' 'KC_SIGNING_KEY_ID=s1' 'LOGGING_LEVEL_COM_AIRECHARGE=INFO'
  } > "$pending/api.env"
  unset db_password

  docker run --rm --pull never --network none --user 1000:1000 \
    --mount "type=bind,src=$pending/keygen,dst=/run/keygen" \
    "$STAGING_KC_IMAGE" node bin/dev-keys.cjs /run/keygen >/dev/null
  install -m 0400 -o 1000 -g 1000 "$pending/keygen/orion-private.pem" "$pending/orion-signing-private.pem"
  install -m 0400 "$pending/keygen/test-fulfiller-private.pem" "$pending/test-fulfiller-private.pem"
  install -m 0400 "$pending/keygen/records-private.pem" "$pending/records-private.pem"
  for key in orion test-fulfiller records; do
    install -m 0400 -o 1000 -g 1000 "$pending/keygen/$key-public.pem" "$pending/kc/$key-public.pem"
    rm -- "$pending/keygen/$key-public.pem" "$pending/keygen/$key-private.pem"
  done
  rm -- "$pending/keygen/kc-dev.json"
  rmdir -- "$pending/keygen"
  cat > "$pending/kc/principals.json" <<'JSON'
{
  "principals": [
    {"id":"orion","role":"merchant","requireAccountAuthorization":true,"keys":{"s1":"/run/kc-config/orion-public.pem"}},
    {"id":"test-partner","role":"fulfiller","keys":{"f1":"/run/kc-config/test-fulfiller-public.pem"}}
  ],
  "recordKeyId":"r1",
  "recordPublicKey":"/run/kc-config/records-public.pem"
}
JSON
  chown 1000:1000 "$pending/kc/"*
  mv -T -- "$pending" "$ops/secrets"
  trap - EXIT
fi

for secret in api.env orion-signing-private.pem mysql/root-password mysql/app-password \
    mysql/client.cnf kc/principals.json kc/orion-public.pem kc/test-fulfiller-public.pem kc/records-public.pem; do
  [[ -s "$ops/secrets/$secret" ]] || fail "Missing deployment secret: $secret."
done

compose=(docker compose --project-directory "$ops" -p "$project" -f "$ops/compose.yml")
"${compose[@]}" config --quiet
diagnostics() {
  local status=$?
  if [[ $status -ne 0 ]]; then
    "${compose[@]}" ps || true
    "${compose[@]}" logs --tail=35 db api kc gateway web || true
  fi
}
trap diagnostics EXIT

"${compose[@]}" up -d --wait --wait-timeout 180 db
"${compose[@]}" up -d --wait --wait-timeout 180 gateway kc
api_ready=false
for attempt in {1..30}; do
  if curl --fail --silent --max-time 5 "http://127.0.0.1:$port/api/categories" >/dev/null; then
    api_ready=true
    break
  fi
  sleep 2
done
[[ "$api_ready" == true ]] || fail 'Orion API did not become ready.'
curl --fail --silent --show-error --max-time 10 "http://127.0.0.1:$port/" >/dev/null
printf 'Orion and KC are ready at http://127.0.0.1:%s/ (Compose project %s)\n' "$port" "$project"
"${compose[@]}" ps
