#!/bin/sh
# Crea lo zip per Windows con l'ultima versione del gioco. Uso: ./crea-zip.sh [file.zip]
set -e
here=$(cd "$(dirname "$0")" && pwd); out=${1:-$here/Stick-Rissa-PC.zip}
case $out in /*) ;; *) out=$PWD/$out;; esac
t=$(mktemp -d); trap 'rm -rf "$t"' EXIT
mkdir -p "$t/Stick-Rissa/gioco"
cp "$here"/../stick-rissa/* "$t/Stick-Rissa/gioco/"
for f in server.ps1 AVVIA-SERVER.bat; do sed 's/\r*$/\r/' "$here/$f" > "$t/Stick-Rissa/$f"; done
rm -f "$out"; cd "$t"; zip -qr "$out" Stick-Rissa
