#!/bin/sh
# Fetches Talaxie Studio's generic Component Kit templates (studio-integration's jet_stub), which every package of this
# repository carries, at the commit Ophiron's build service uses (talaxie-commit.txt), without history.
#
#   fetch-templates.sh <target dir>
set -eu
HERE=$(cd "$(dirname "$0")" && pwd)
COMMIT=$(cat "$HERE/../talaxie-commit.txt")
DIR=$1
git init -q "$DIR"
cd "$DIR"
git remote add origin https://github.com/Talaxie/studio-se-master.git
git config core.sparseCheckout true
echo "/tdi-studio-se/main/plugins/org.talend.sdk.component.studio-integration/jet_stub/" > .git/info/sparse-checkout
git fetch -q --depth 1 --filter=blob:none origin "$COMMIT"
git checkout -q FETCH_HEAD
echo "Talaxie Studio $COMMIT: templates fetched"
