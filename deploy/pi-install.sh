#!/usr/bin/env bash
# One-shot installer for the Raspberry Pi (64-bit Raspberry Pi OS, Pi 4/5), same pattern as the
# other fleet apps (Mothership, PaperTrader, Orbit, Jarvis). Run from the project folder:
#   bash deploy/pi-install.sh [--sleep]
# Safe to re-run: it rebuilds and restarts with the current code; the market's database is kept.
# Clyde is an on-demand app on the Pi: Mothership (port 8500) wakes it and puts it back to sleep.
# --sleep leaves it stopped once it's built.
set -euo pipefail
cd "$(dirname "$0")/.."

say() { printf '\n\033[1;36m==> %s\033[0m\n' "$*"; }
die() { printf '\n\033[1;31mERROR: %s\033[0m\n' "$*"; exit 1; }

say "Checking the system"
[ "$(uname -m)" = "aarch64" ] || die "needs 64-bit Raspberry Pi OS (uname -m says $(uname -m))"
if [ ! -f .env ]; then
    cp .env.example .env
    sed -i "s/^CLYDE_PORT=.*/CLYDE_PORT=8503/; s/^CLYDE_MEM=.*/CLYDE_MEM=768m/; s/^CLYDE_DB_MEM=.*/CLYDE_DB_MEM=256m/" .env
    sed -i "s/^POSTGRES_PASSWORD=.*/POSTGRES_PASSWORD=$(head -c 18 /dev/urandom | base64 | tr -dc A-Za-z0-9)/" .env
    echo "  created .env (port 8503, Pi-sized memory caps, a random database password)"
fi
PORT=$(grep -E '^CLYDE_PORT=' .env | cut -d= -f2); PORT=${PORT:-8080}

say "Docker"
command -v docker >/dev/null || { curl -fsSL https://get.docker.com | sh; sudo usermod -aG docker "$USER"; }
DOCKER="docker"
docker info >/dev/null 2>&1 || DOCKER="sudo docker"

say "Building and starting (the first build compiles Java: allow 10-20 minutes on a Pi 4)"
$DOCKER compose up -d --build

say "Waiting for the exchange"
for _ in $(seq 1 90); do curl -fs "http://localhost:$PORT/actuator/health" >/dev/null && break; sleep 3; done
curl -fs "http://localhost:$PORT/actuator/health" >/dev/null || die "Clyde didn't come up: $DOCKER compose logs exchange"

if [ "${1:-}" = "--sleep" ]; then
    say "Putting it to sleep (wake it from Mothership)"
    $DOCKER compose stop
fi

say "Done"
echo "Clyde Exchange: http://$(hostname).local:$PORT"
