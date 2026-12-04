#!/bin/bash

# Define the application path relative to this script
app_path="${2:-$(dirname "$0")/nemessixpaste}"

# Check if a PID is provided and if it is a number
if [ $# -ge 1 ]; then
    pid=$1
    if [[ $pid =~ ^[0-9]+$ ]]; then
        # Check if the process exists and wait for it to stop
        while kill -0 $pid 2>/dev/null; do
            echo "Process $pid is still running."
            sleep 0.5  # Check every 500 ms
        done
        echo "Process $pid has stopped."
    else
        echo "Warning: Provided PID is not a number. Starting the application immediately."
    fi
fi

# Ensure JVM uses UTF-8 filename encoding (sun.jnu.encoding) even if launched under C/POSIX locale
case "${LC_ALL:-${LC_CTYPE:-${LANG:-}}}" in
    ""|C|POSIX)
        if locale -a 2>/dev/null | grep -qiE '^C\.utf-?8$'; then
            export LANG=C.UTF-8
        fi
        ;;
esac

# Set the DISPLAY and replace this helper shell with the relaunched application
export DISPLAY=$DISPLAY
exec "$app_path" </dev/null
