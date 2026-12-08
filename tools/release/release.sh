#!/usr/bin/env bash
set -euo pipefail

# Cut a Zapstore client release. Run from the zapstore repo:
#   make release
#   make release-check    # does not build, push, or publish
#
# Two APKs are built from one commit:
#   update APK  no catalog bundle; the GitHub release and Zapstore carry it (zapstore-<version>.apk)
#   bundle APK  ships the pinned catalog bundle; it goes to the server with that bundle, next to each other:
#                 https://zapstore.dev/downloads/zapstore-<version>-bundle.apk
#                 https://zapstore.dev/downloads/catalog-<epoch>.tar.zst
# The bundle is pinned in gradle.properties (catalogPinSha256, catalogPinUrl) and committed before the build, so
# the tag holds what tools/release/verify.sh rebuilds both APKs from.
#
# At the end, ../webapp/lib/apk.ts is edited to offer the bundle APK: its URL in /downloads, version, sha256 and
# size. The website carries the catalog, so a first install is already up to date. The webapp is its own
# repository: the script leaves that change uncommitted.
#
# The server is production, over the ssh control socket: SSH_SOCK_production from the environment,
# ../infra/.env, ../infra/config.env, or /tmp/ssh-production.sock. Open it first. The files are copied to
# /var/lib/zapstore/downloads, which Caddy serves at /downloads.

client=$(cd "$(dirname "$0")/../.." && pwd)
infra=${INFRA_DIR:-$client/../infra}
webapp=${WEBAPP_DIR:-$client/../webapp}
cd "$client"

check_only=0
if [ "${1:-}" = "--check" ]; then
	check_only=1
elif [ -n "${1:-}" ]; then
	echo "usage: tools/release/release.sh [--check]" >&2
	exit 2
fi

die() {
	echo "$*" >&2
	exit 1
}

downloads_url=https://zapstore.dev/downloads
downloads_dir=/var/lib/zapstore/downloads
ssh_target=zapstore@production
# The site's pinned download. Its ZAPSTORE_APK block names the bundle APK in the downloads folder.
site_apk_ts=$webapp/lib/apk.ts

# The socket path: explicit SSH_SOCK_production wins, else ../infra/.env, ../infra/config.env, or the default.
sock=${SSH_SOCK_production:-}
if [ -z "$sock" ]; then
	sock=/tmp/ssh-production.sock
	for f in "$infra/config.env" "$infra/.env"; do
		[ -f "$f" ] || continue
		v=$(sed -n 's/^[[:space:]]*SSH_SOCK_production=//p' "$f" | tail -n 1 | sed -e 's/^["'\'']//' -e 's/["'\'']$//')
		[ -z "$v" ] || sock=$v
	done
fi

sha256_of() {
	if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi
}

# pin_property NAME VALUE: set a line that gradle.properties already has.
pin_property() {
	local tmp
	grep -q "^$1=" gradle.properties || die "gradle.properties has no $1= line to fill"
	tmp=$(mktemp)
	sed "s#^$1=.*#$1=$2#" gradle.properties >"$tmp" && cat "$tmp" >gradle.properties
	rm -f "$tmp"
}

# pin_catalog: fetch the relay's full catalog bundle, check it, save it as build/release/catalog-<epoch>.tar.zst,
# and write the pin into gradle.properties. Sets $epoch. The relay keeps only its latest epoch, so the saved copy is
# what gets uploaded and what the bundle APK is built from.
pin_catalog() {
	local relay=${CATALOG_RELAY:-wss://relay.zapstore.dev} signer=${CATALOG_PUBKEY:-} origin work bundle bytes info manifest_signer from
	if [ -z "$signer" ]; then
		[ "$relay" = wss://relay.zapstore.dev ] || die "CATALOG_PUBKEY is needed for $relay"
		signer=$(sed -n 's/^[[:space:]]*val productionCatalogPubkey = "\([0-9a-f]*\)".*/\1/p' build.gradle.kts | head -n 1)
		[ -n "$signer" ] || die "no production catalog key in build.gradle.kts"
	fi
	origin=$(printf '%s' "$relay" | sed -e 's#^wss://#https://#' -e 's#^ws://#http://#' -e 's#/*$##')
	work=$(mktemp -d)
	trap 'rm -rf "${work:-}"' EXIT
	bundle=$work/bundle.tar.zst
	curl -fsS --retry 3 --max-time 1200 -o "$bundle" "$origin/v1/bundle?from=0&v=$version" ||
		die "could not fetch the catalog bundle from $origin"
	bytes=$(wc -c <"$bundle" | tr -d ' ')
	[ "$bytes" -gt 0 ] && [ "$bytes" -le 268435456 ] || die "catalog bundle is $bytes bytes; the app accepts up to 268435456"
	zstd -dc "$bundle" >"$work/bundle.tar" || die "catalog bundle is not zstd"
	tar -xOf "$work/bundle.tar" manifest.json >"$work/manifest.json" || die "catalog bundle has no manifest.json"
	info=$(python3 -c '
import json, sys
event = json.load(open(sys.argv[1]))
tags = {t[0]: t[1] for t in event["tags"] if len(t) > 1}
print(event["pubkey"], tags["from"], tags["to"], event["created_at"])
' "$work/manifest.json") || die "catalog manifest is not a signed event with from/to tags"
	read -r manifest_signer from epoch _ <<<"$info"
	[ "$manifest_signer" = "$signer" ] || die "catalog bundle is signed by $manifest_signer, not $signer"
	[ "$from" = 0 ] || die "catalog bundle starts at epoch $from; the app needs a full bundle (from=0)"
	mkdir -p build/release
	cp -f "$bundle" "build/release/catalog-$epoch.tar.zst"
	rm -rf "$work"
	pin_property catalogPinSha256 "$(sha256_of "build/release/catalog-$epoch.tar.zst")"
	pin_property catalogPinUrl "$downloads_url/catalog-$epoch.tar.zst"
	echo "pinned catalog epoch $epoch ($bytes bytes)"
}

# sign_apk bundle|update DEST: build it, sign it with hotbox, leave the signed APK at DEST.
sign_apk() {
	local unsigned=build/outputs/apk/release/zapstore-release-unsigned.apk signed
	tools/release/build-apk.sh "$1" >/dev/null
	signed=$(hotbox sign "$unsigned" | sed -n '1p')
	[ -f "$signed" ] || die "hotbox wrote no APK (got '$signed')"
	mv -f "$signed" "$2"
	if [ -f "$signed.idsig" ]; then mv -f "$signed.idsig" "$2.idsig"; fi
}

# publish_file FILE: copy it to the downloads folder over the control socket, check the sha256 the server
# computes, and check the public URL serves the same size. It is written under a temporary name and moved into
# place, so Caddy never serves a partial file.
publish_file() {
	local file=$1 name sum size remote
	name=$(basename "$file")
	sum=$(sha256_of "$file")
	size=$(wc -c <"$file" | tr -d ' ')
	scp -q -o BatchMode=yes -o ControlMaster=no -o ControlPath="$sock" "$file" "$ssh_target:$downloads_dir/.$name.part" ||
		die "copy of $name to production failed"
	remote=$(ssh -o BatchMode=yes -o ControlMaster=no -o ControlPath="$sock" "$ssh_target" \
		"chmod 0644 '$downloads_dir/.$name.part' && mv -f '$downloads_dir/.$name.part' '$downloads_dir/$name' && sha256sum '$downloads_dir/$name'" |
		cut -d' ' -f1) || die "could not put $name in place on production"
	[ "$remote" = "$sum" ] || die "production has sha256 ${remote:-nothing} for $name; expected $sum"
	remote=$(curl -fsSI --retry 3 "$downloads_url/$name" | tr -d '\r' | awk 'tolower($1) == "content-length:" { print $2 }')
	[ "$remote" = "$size" ] || die "$downloads_url/$name serves ${remote:-nothing} bytes; expected $size"
	echo "published $downloads_url/$name"
}

# record_release VERSION EPOCH FILE: upsert <version>\t<epoch>\t<size> into downloads/releases.tsv on
# production so infra/misc/adoption.sh has exact catalog pins and APK sizes even if old files are pruned.
record_release() {
	local ver=$1 ep=$2 file=$3 size
	size=$(wc -c <"$file" | tr -d ' ')
	ssh -o BatchMode=yes -o ControlMaster=no -o ControlPath="$sock" "$ssh_target" \
		"bash -s '$downloads_dir/releases.tsv' '$ver' '$ep' '$size'" <<'EOF' || die "could not update $downloads_dir/releases.tsv"
set -euo pipefail
path=$1 ver=$2 ep=$3 size=$4
tmp="${path}.part.$$"
if [ -f "$path" ]; then
	awk -F '\t' -v v="$ver" '$1 != v' "$path" >"$tmp"
else
	: >"$tmp"
fi
printf '%s\t%s\t%s\n' "$ver" "$ep" "$size" >>"$tmp"
chmod 0644 "$tmp"
mv -f "$tmp" "$path"
EOF
	echo "recorded $ver (epoch $ep, $size bytes) in $downloads_dir/releases.tsv"
}

# set_site_apk FILE: point the site's download (webapp/lib/apk.ts, ZAPSTORE_APK) at FILE, the bundle APK, with its
# URL in the downloads folder, version, sha256 and size. Only the block for Zapstore changes; minAndroid and the
# certificate stay, and the GitHub fallback goes, since the file is served from here. The sha256 is of FILE, and the
# site shows it for people to check what they downloaded. The webapp is another repository, so this edits the file
# and leaves the commit and the deploy to you.
set_site_apk() {
	local file=$1 sum size url=$downloads_url/zapstore-$version-bundle.apk
	sum=$(sha256_of "$file")
	size=$(wc -c <"$file" | tr -d ' ')
	python3 - "$site_apk_ts" "$version" "$sum" "$size" "$url" <<'PY' || die "released, but webapp/lib/apk.ts was not changed; set version $version, sha256 $sum, size $size and url $url there by hand"
import re
import sys

path, version, sha256, size, url = sys.argv[1:6]
source = open(path).read()
found = re.search(r"export const ZAPSTORE_APK: ApkRelease = \{.*?\n\};", source, re.S)
if not found:
    sys.exit("apk.ts has no ZAPSTORE_APK block")
block = found.group(0)


def keep(key):
    match = re.search(r"\n  %s: ([^\n]*),\n" % key, block)
    if not match:
        sys.exit("ZAPSTORE_APK has no %s line" % key)
    return match.group(1)


block = (
    "export const ZAPSTORE_APK: ApkRelease = {\n"
    "  version: '%s',\n"
    "  sha256: '%s',\n"
    "  size: %s,\n"
    "  minAndroid: %s,\n"
    "  certificate: %s,\n"
    "  url: '%s',\n"
    "};"
) % (version, sha256, "{:,}".format(int(size)).replace(",", "_"), keep("minAndroid"), keep("certificate"), url)
if block == found.group(0):
    print("webapp/lib/apk.ts already names %s" % version)
else:
    open(path, "w").write(source.replace(found.group(0), block))
    print("webapp/lib/apk.ts now names %s (%s bytes, sha256 %s); commit and deploy the webapp" % (version, size, sha256))
PY
}

version=$(sed -n 's/^[[:space:]]*versionName = "\([^"]*\)".*/\1/p' build.gradle.kts | head -n 1)
code=$(sed -n 's/^[[:space:]]*versionCode = \([0-9][0-9]*\).*/\1/p' build.gradle.kts | head -n 1)
if [ -z "$version" ] || [ -z "$code" ]; then
	echo "versionName or versionCode is missing from build.gradle.kts" >&2
	exit 1
fi

case "$version" in
*.*.*) ;;
*)
	echo "versionName $version is not x.y.z" >&2
	exit 1
	;;
esac
major=${version%%.*}
rest=${version#*.}
minor=${rest%%.*}
patch=${rest#*.}
if [ -z "$major" ] || [ -z "$minor" ] || [ -z "$patch" ]; then
	echo "versionName $version is not x.y.z" >&2
	exit 1
fi
case "$major$minor$patch" in
*[!0-9]*)
	echo "versionName $version is not x.y.z" >&2
	exit 1
	;;
esac
# 2.0.N stays on the version codes already shipped: 6000 + N.
if [ "$major" = "2" ] && [ "$minor" = "0" ]; then
	expect=$((6000 + patch))
	if [ "$code" != "$expect" ]; then
		echo "versionCode is $code; $version needs $expect" >&2
		exit 1
	fi
fi
prev_code=$(git log -n 80 -p -- build.gradle.kts | sed -n 's/^-[[:space:]]*versionCode = \([0-9][0-9]*\).*/\1/p' | head -n 1)
if [ -z "$prev_code" ]; then
	echo "could not find the previous versionCode in build.gradle.kts history" >&2
	exit 1
fi
if [ "$code" -le "$prev_code" ]; then
	echo "versionCode $code does not increase past $prev_code" >&2
	exit 1
fi

notes=$(awk -v ver="$version" '
	index($0, "## [" ver "]") == 1 { found = 1 }
	found && /^## / && index($0, "## [" ver "]") != 1 { exit }
	found { print }
' CHANGELOG.md)
if [ -z "$notes" ]; then
	echo "CHANGELOG.md has no notes under ## [$version]" >&2
	exit 1
fi
printf '%s\n' "$notes" | grep -q '^- ' || {
	echo "CHANGELOG.md section ## [$version] has no entries" >&2
	exit 1
}

branch=$(git rev-parse --abbrev-ref HEAD)
if [ "$branch" != "master" ]; then
	echo "branch is $branch, not master" >&2
	exit 1
fi
if [ -n "$(git status --porcelain)" ]; then
	echo "working tree is dirty; commit or stash before cutting a release" >&2
	exit 1
fi

for cmd in hotbox zsp gh git python3 curl zstd tar; do
	command -v "$cmd" >/dev/null 2>&1 || {
		echo "$cmd is not on PATH" >&2
		exit 1
	}
done
if [ ! -f .env ]; then
	echo ".env is missing; hotbox sign and zsp publish read it" >&2
	exit 1
fi
perm=$(stat -f '%OLp' .env 2>/dev/null || stat -c '%a' .env)
if [ "$perm" != "600" ]; then
	echo ".env is mode $perm; it must be 600" >&2
	exit 1
fi
# Ask the control master itself: a stale socket file passes a -S test, and some sandboxes cannot stat the socket's folder.
ssh -o BatchMode=yes -o ControlMaster=no -o ControlPath="$sock" -O check "$ssh_target" >/dev/null 2>&1 ||
	die "production socket is not open: $sock (ssh -M -S ... -f -N zapstore@production)"
if ! pgrep -x hotbox >/dev/null 2>&1; then
	echo "hotbox is not running" >&2
	exit 1
fi

[ -f "$site_apk_ts" ] && grep -q '^export const ZAPSTORE_APK: ApkRelease = {' "$site_apk_ts" ||
	die "$site_apk_ts has no ZAPSTORE_APK block for the release to update"
site_block=$(awk '/^export const ZAPSTORE_APK: ApkRelease = \{/ { on = 1 } on { print } on && /^\};/ { exit }' "$site_apk_ts")
for key in minAndroid certificate; do
	printf '%s\n' "$site_block" | grep -q "^  $key: " || die "$site_apk_ts: ZAPSTORE_APK has no $key line the release can keep"
done

echo "ready $version ($code)"
if [ "$check_only" -eq 1 ]; then
	exit 0
fi

site_file=
if gh release view "$version" >/dev/null 2>&1; then
	assets=$(gh release view "$version" --json assets -q '.assets[].name')
	printf '%s\n' "$assets" | grep -qxF "zapstore-$version.apk" || die "GitHub release $version exists without zapstore-$version.apk"
	echo "GitHub release $version is already up; publishing to Zapstore"
else
	if git rev-parse -q --verify "refs/tags/$version" >/dev/null; then
		die "tag $version exists but its GitHub release does not; resolve that before cutting the release"
	fi
	pin_catalog
	git add gradle.properties
	# A rerun after a failed build pins the same epoch again: that commit is already there.
	git diff --cached --quiet gradle.properties || git commit -q -m "Pin catalog epoch $epoch for $version"

	stage=$(mktemp -d)
	notes_file=$(mktemp)
	trap 'rm -rf "$stage" "$notes_file"' EXIT
	bundle=$stage/zapstore-$version-bundle.apk
	update=$stage/zapstore-$version.apk
	site_file=$bundle
	sign_apk bundle "$bundle"
	sign_apk update "$update"
	printf '%s\n' "$notes" >"$notes_file"

	# The server first: a failed copy must not leave a pushed tag whose pin names a URL that is not there.
	ssh -o BatchMode=yes -o ControlMaster=no -o ControlPath="$sock" "$ssh_target" "install -d -m 0755 '$downloads_dir'" ||
		die "could not reach production over $sock"
	publish_file "build/release/catalog-$epoch.tar.zst"
	publish_file "$bundle"
	record_release "$version" "$epoch" "$bundle"

	# An annotated tag on the commit that was built, which is the commit the APKs record.
	git tag -a "$version" -m "Release $version (build $code)"
	git push origin master "$version"
	gh release create "$version" \
		--title "$version" \
		--notes-file "$notes_file" \
		"$update"
	echo "GitHub release: $(gh release view "$version" --json url -q .url)"
fi

zsp publish -q --json

# A rerun with the GitHub release already up did not build the bundle APK; the copy in the downloads folder is the
# file the site will serve, so it is the one to hash.
if [ -z "$site_file" ]; then
	fetched=$(mktemp -d)
	trap 'rm -rf "$fetched"' EXIT
	curl -fsS --retry 3 --max-time 1200 -o "$fetched/zapstore-$version-bundle.apk" "$downloads_url/zapstore-$version-bundle.apk" ||
		die "released, but could not download $downloads_url/zapstore-$version-bundle.apk to update webapp/lib/apk.ts"
	site_file=$fetched/zapstore-$version-bundle.apk
fi
set_site_apk "$site_file"
