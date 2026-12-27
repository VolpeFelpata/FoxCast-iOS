#!/usr/bin/env bash
# Scarica le liste filtri e genera le regole incluse nell'app.
set -euo pipefail
cd "$(dirname "$0")"
mkdir -p lists
get() { curl -fsSL --retry 3 "$2" -o "lists/$1"; }

get easylist.txt      https://easylist.to/easylist/easylist.txt
get easyprivacy.txt   https://easylist.to/easylist/easyprivacy.txt
# Liste aggiuntive: se una non risponde si prosegue senza
get italy.txt  https://easylist-downloads.adblockplus.org/easylistitaly.txt || echo "::warning::lista italiana non scaricata"
get ublock.txt https://ublockorigin.github.io/uAssets/filters/filters.txt || echo "::warning::lista uBlock non scaricata"
get brave.txt  https://raw.githubusercontent.com/brave/adblock-lists/master/brave-lists/brave-specific.txt || echo "::warning::lista Brave non scaricata"

rm -rf ../FoxCast/Rules
cargo run --release -- ../FoxCast/Rules lists/*.txt
