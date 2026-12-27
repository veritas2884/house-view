#!/bin/sh
set -eu
umask 077
dir=$(mktemp -d)
trap 'unlink "$dir/ticket"; rmdir "$dir"' EXIT
cat > "$dir/ticket"
export FICTIONAL_HOME="$dir/ticket"
gradle --no-daemon --console plain -p "$(dirname "$0")/../android" :app:testDebugUnitTest --rerun-tasks
