#!/usr/bin/env bash
set -eu
project="${1:-Project}"
mode="${2:-client}"
version="$(java -version 2>&1)"
if [[ ! "$version" =~ ([0-9]+) ]] || (( BASH_REMATCH[1] < 26 )); then
    echo "Use Java 26 or later"; exit 1
fi
case "$mode" in
    gui) entry="Client.ClientUI" ;; # ja692 - 12/12/2026 - Start Swing with the course launcher
    client) entry="Client.Client" ;;
    server) entry="Server.Server" ;;
    *) echo "Use client, gui or server"; exit 1 ;;
esac
namespace="${project//\//.}"
java "$namespace.$entry" "${@:3}"






















