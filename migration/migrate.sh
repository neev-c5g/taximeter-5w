#!/system/bin/sh
# Run as root after BOTH APKs are installed. Never removes the old package/data.
set -eu
old=dev.ev6.taximeter.prototype
new=dev.neevc5g.taximeter
root=${TAXIMETER_MIGRATION_TEST_ROOT:-}
mod=${HMGAPI_MOD_DIR:?HMGAPI_MOD_DIR required}
olddata="$root/data/data/$old"
newdata="$root/data/data/$new"
packages="$root/data/system/packages.list"
stage="$newdata/.neev-migration-staging"
marker="$newdata/files/.legacy-migration-v1"
conflict="$newdata/files/.legacy-migration-conflict"
journal="$root/data/hmgapi/state/taximeter-migration-v1"
old_disabled=0
new_disabled=0
old_changed=0
new_changed=0
committed=0
journal_owned=0
lock="$root/data/hmgapi/state/taximeter-migration-v1.lock"
lock_owned=0
lock_candidate="$lock.$$"
boot_file="$root/proc/sys/kernel/random/boot_id"
[ -n "$root" ] || boot_file=/proc/sys/kernel/random/boot_id
proc_start() {
  stat_file="${root}/proc/$1/stat"
  [ -r "$stat_file" ] || return 1
  stat_line=$(cat "$stat_file") || return 1
  # Remove pid and parenthesized comm (which may contain spaces). The first
  # remaining word starts at field 3; starttime occupies word 20.
  case "$stat_line" in *") "*) stat_line=${stat_line##*) };; *) return 1;; esac
  set -- $stat_line
  [ "$#" -ge 20 ] || return 1
  shift 19
  case "$1" in ''|*[!0-9]*) return 1;; esac
  echo "$1"
}
lock_acquire() {
  [ -r "$boot_file" ] || fail "boot identifier unavailable"
  boot=$(cat "$boot_file")
  if [ -n "$root" ]; then mkdir -p "$root/proc/$$"; : > "$root/proc/$$/stat"; fi
  start=$(proc_start $$) || fail "process identity unavailable"
  umask 077
  echo "$$ $boot $start" > "$lock_candidate"
  if ln "$lock_candidate" "$lock" 2>/dev/null; then lock_owned=1; return; fi
  # Serialize stale lock removal. A crash while holding the reaper itself
  # fails closed for manual recovery rather than risking parallel migrations.
  mkdir "$lock.reap" 2>/dev/null || fail "migration lock recovery busy"
  if [ -f "$lock" ]; then
    read -r owner owner_boot owner_start < "$lock" || :
    case "${owner:-}" in ''|*[!0-9]*) rmdir "$lock.reap"; fail "invalid migration lock";; esac
    live=0
    if [ "${owner_boot:-}" = "$boot" ] && kill -0 "$owner" 2>/dev/null; then
      current=$(proc_start "$owner" 2>/dev/null || :)
      if [ -z "$current" ] || [ "$current" = "${owner_start:-}" ]; then live=1; fi
    fi
    if [ "$live" -eq 0 ]; then rm -f "$lock"; fi
  fi
  rmdir "$lock.reap"
  ln "$lock_candidate" "$lock" 2>/dev/null || fail "migration already running"
  lock_owned=1
}
lock_release() {
  if [ "$lock_owned" -eq 1 ]; then rm -f "$lock"; fi
  rm -f "$lock_candidate"
}

fail() { echo "taximeter migration: $*" >&2; exit 1; }
require_uid() {
  while read -r name uid rest; do
    if [ "$name" = "$1" ]; then
      case "$uid" in ''|*[!0-9]*) return 1;; esac
      [ "$uid" -ge 10000 ] || return 1
      echo "$uid"
      return 0
    fi
  done < "$packages"
  return 1
}
is_disabled() {
  values=$(pm list packages -d) || return 2
  for value in $values; do [ "$value" != "package:$1" ] || return 0; done
  return 1
}
digest() { value=$(md5 "$1") || return 1; echo "${value%% *}"; }
apk_matches() {
  path=$(pm path "$1") || return 1
  case "$path" in package:*) path=${path#package:};; *) return 1;; esac
  [ -f "$path" ] && [ -f "$2" ] || return 1
  [ "$(digest "$path")" = "$(digest "$2")" ]
}
empty_dir() {
  if [ ! -e "$1" ] && [ ! -L "$1" ]; then return 0; fi
  [ -d "$1" ] && [ ! -L "$1" ] || return 1
  for f in "$1"/* "$1"/.[!.]* "$1"/..?*; do
    [ ! -e "$f" ] && [ ! -L "$f" ] || return 1
  done
  return 0
}
safe_tree() {
  [ ! -L "$1" ] || return 1
  [ -d "$1" ] || return 1
  for f in "$1"/* "$1"/.[!.]* "$1"/..?*; do
    [ -e "$f" ] || [ -L "$f" ] || continue
    [ ! -L "$f" ] || return 1
    if [ -d "$f" ]; then safe_tree "$f" || return 1
    elif [ ! -f "$f" ]; then return 1
    fi
  done
}
same_tree() {
  [ -d "$1" ] && [ -d "$2" ] || return 1
  for f in "$1"/* "$1"/.[!.]* "$1"/..?*; do
    [ -e "$f" ] || [ -L "$f" ] || continue
    [ ! -L "$f" ] || return 1
    target="$2/${f##*/}"
    if [ -d "$f" ]; then same_tree "$f" "$target" || return 1
    else [ -f "$target" ] && [ "$(digest "$f")" = "$(digest "$target")" ] || return 1
    fi
  done
}
# Android 4.4 toolbox chown has no -R option: walk the tree instead.
chown_tree() {
  [ ! -L "$1" ] || return 1
  chown "$2" "$1" || return 1
  [ -d "$1" ] || return 0
  for f in "$1"/* "$1"/.[!.]* "$1"/..?*; do
    [ -e "$f" ] || [ -L "$f" ] || continue
    chown_tree "$f" "$2" || return 1
  done
}
fix_modes() {
  chmod 700 "$1"
  for f in "$1"/* "$1"/.[!.]* "$1"/..?*; do
    [ -e "$f" ] || [ -L "$f" ] || continue
    [ ! -L "$f" ] || return 1
    if [ -d "$f" ]; then fix_modes "$f" || return 1
    elif [ -f "$f" ]; then chmod 600 "$f" || return 1
    else return 1
    fi
  done
}
marker_ok() {
  [ -f "$marker" ] && [ ! -L "$marker" ] || return 1
  first= extra=
  { IFS= read -r first && [ "$first" = ok ] && ! IFS= read -r extra && [ -z "$extra" ]; } < "$marker"
}
running_trip() {
  # Android may restore meter.xml.bak in place of the primary preferences.
  # A running or unreadable state in either copy must defer migration.
  for pref in "$olddata/shared_prefs/meter.xml" "$olddata/shared_prefs/meter.xml.bak"; do
    [ -e "$pref" ] || [ -L "$pref" ] || continue
    [ -f "$pref" ] && [ ! -L "$pref" ] && [ -r "$pref" ] || return 0
    if grep 'name="running"' "$pref" >/dev/null 2>&1; then
      grep 'name="running"' "$pref" | grep 'value="false"' >/dev/null 2>&1 || return 0
      grep 'name="running"' "$pref" | grep 'value="true"' >/dev/null 2>&1 && return 0
    fi
  done
  return 1
}
restore_on_failure() {
  [ "$committed" -eq 0 ] || return 0
  # Original files were only read. Leave any partial target untouched for review;
  # the app gate rejects it without the final marker.
  recovered=1
  [ "$new_changed" -eq 0 ] || pm enable "$new" >/dev/null 2>&1 || recovered=0
  [ "$old_changed" -eq 0 ] || pm enable "$old" >/dev/null 2>&1 || recovered=0
  if [ "$recovered" -eq 1 ] && [ "$journal_owned" -eq 1 ] && [ -d "$journal" ]; then
    rm -f "$journal/old-enabled" "$journal/new-enabled"
    rmdir "$journal" 2>/dev/null || :
  fi
}
on_exit() { restore_on_failure; lock_release; }
trap on_exit EXIT
trap 'exit 1' HUP INT TERM
# Android 4.4 toolbox id has no -u option: read the uid from its plain output.
case "$(id)" in "uid=0("*) ;; *) fail "root required";; esac
lock_acquire
# Incomplete journal means interruption while writing state before any disable,
# or while removing it after restoration/commit. No disable occurs until both
# entries exist; both apps are restored before cleanup on failure.
if [ -d "$journal" ] && { [ ! -f "$journal/old-enabled" ] || [ ! -f "$journal/new-enabled" ]; }; then
  rm -f "$journal/old-enabled" "$journal/new-enabled"
  rmdir "$journal" || fail "cannot clear incomplete recovery journal"
fi
if [ -d "$journal" ]; then
  # A prior process or power interruption may have left the old app disabled.
  # Restore its pre-migration enabled state before retrying; partial new files
  # remain untouched and must be reviewed rather than overwritten.
  [ -f "$journal/old-enabled" ] && [ -f "$journal/new-enabled" ] || fail "incomplete recovery journal"
  old_was=$(cat "$journal/old-enabled")
  new_was=$(cat "$journal/new-enabled")
  case "$old_was:$new_was" in 0:0|0:1|1:0|1:1) ;; *) fail "invalid recovery journal";; esac
  if marker_ok; then
    # Publish the marker only after copying files and a disk sync.
    [ "$new_was" -eq 0 ] || pm enable "$new" >/dev/null || fail "cannot restore new app"
    rm -f "$journal/old-enabled" "$journal/new-enabled"
    rmdir "$journal" || fail "cannot clear recovery journal"
    committed=1
    echo "taximeter migration: completed before interruption"
    exit 0
  fi
  recovered=1
  [ "$old_was" -eq 0 ] || pm enable "$old" >/dev/null || recovered=0
  [ "$new_was" -eq 0 ] || pm enable "$new" >/dev/null || recovered=0
  [ "$recovered" -eq 1 ] || fail "recovery incomplete; old app restore attempted"
  rm -f "$journal/old-enabled" "$journal/new-enabled"
  rmdir "$journal" || fail "cannot clear recovery journal"
  fail "interrupted migration recovered; partial target needs review"
fi
[ -f "$packages" ] || fail "package database unavailable"
[ -d "$newdata" ] && [ ! -L "$newdata" ] || fail "new app data unavailable"
new_uid=$(require_uid "$new") || fail "new package missing"
apk_matches "$new" "$mod/app/Taximeter.apk" || fail "new APK differs from installed module"
if old_uid=$(require_uid "$old"); then
  [ -d "$olddata" ] && [ ! -L "$olddata" ] || fail "legacy data unavailable"
  [ "$old_uid" != "$new_uid" ] || fail "unexpected shared uid"
  apk_matches "$old" "$mod/app/LegacyTaximeter.apk" || fail "legacy APK differs from retained package"
else
  # A truly fresh installation does not need a legacy APK or data copy. If a
  # legacy directory or package survives, never assume it can be discarded.
  [ ! -e "$olddata" ] && [ ! -L "$olddata" ] || fail "legacy data exists without a package"
  # Android 4.4 pm path exits 0 with no output for a missing package: read the output.
  case "$(pm path "$old" 2>/dev/null)" in package:*) fail "legacy package database inconsistent";; esac
  [ ! -e "$journal" ] || fail "recovery journal exists without legacy package"
  mkdir -p "$newdata/files"
  [ ! -L "$newdata/files" ] || fail "unexpected target symlink"
  chown "$new_uid:$new_uid" "$newdata/files"
  chmod 700 "$newdata/files"
  echo ok > "$marker.tmp"
  chown "$new_uid:$new_uid" "$marker.tmp"
  chmod 600 "$marker.tmp"
  mv "$marker.tmp" "$marker"
  sync
  committed=1
  echo "taximeter migration: fresh installation"
  exit 0
fi

if marker_ok; then
  # HMG can re-enable the old app on module toggle. Its data may have
  # changed since migration: never disable it or choose one data set silently.
  [ ! -e "$conflict" ] && [ ! -L "$conflict" ] || fail "legacy/new data conflict requires manual review"
  if is_disabled "$old"; then :; else
    rc=$?; [ "$rc" -eq 1 ] || fail "legacy enabled state unavailable"
    [ ! -L "$conflict.tmp" ] || fail "unsafe conflict marker"
    echo conflict > "$conflict.tmp"
    chown "$new_uid:$new_uid" "$conflict.tmp"
    chmod 600 "$conflict.tmp"
    mv "$conflict.tmp" "$conflict"
    sync
    fail "legacy app re-enabled; data conflict requires manual review"
  fi
  committed=1
  echo "taximeter migration: already completed"
  exit 0
fi
running_trip && fail "active trip; retry after the trip ends"
[ ! -e "$olddata/files/.legacy-migration-v1" ] && [ ! -L "$olddata/files/.legacy-migration-v1" ] || fail "legacy marker name already exists"
[ ! -e "$olddata/files/.legacy-migration-conflict" ] && [ ! -L "$olddata/files/.legacy-migration-conflict" ] || fail "legacy conflict marker name already exists"
[ ! -e "$olddata/files/.legacy-migration-v1.tmp" ] && [ ! -L "$olddata/files/.legacy-migration-v1.tmp" ] || fail "legacy temporary marker name already exists"
for name in shared_prefs databases files; do
  [ ! -L "$newdata/$name" ] || fail "unexpected target symlink"
  empty_dir "$newdata/$name" || fail "new app already has data; manual review required"
  if [ -e "$olddata/$name" ]; then safe_tree "$olddata/$name" || fail "unsafe legacy data tree"; fi
done
[ ! -e "$stage" ] && [ ! -L "$stage" ] || fail "existing staging data; manual review required"
if is_disabled "$old"; then old_disabled=1; else rc=$?; [ "$rc" -eq 1 ] || fail "legacy enabled state unavailable"; fi
if is_disabled "$new"; then new_disabled=1; else rc=$?; [ "$rc" -eq 1 ] || fail "new enabled state unavailable"; fi
mkdir "$journal" || fail "cannot create recovery journal"
journal_owned=1
chmod 700 "$journal"
echo $((1-old_disabled)) > "$journal/old-enabled"
echo $((1-new_disabled)) > "$journal/new-enabled"
sync
if [ "$old_disabled" -eq 0 ]; then old_changed=1; pm disable "$old" >/dev/null || fail "cannot pause old app"; fi
if [ "$new_disabled" -eq 0 ]; then new_changed=1; pm disable "$new" >/dev/null || fail "cannot pause new app"; fi
am force-stop "$old" || fail "cannot stop old app"
am force-stop "$new" || fail "cannot stop new app"
running_trip && fail "active trip; original data retained"
mkdir "$stage"
chmod 700 "$stage"
for name in shared_prefs databases files; do
  if [ -d "$olddata/$name" ]; then
    cp -r "$olddata/$name" "$stage/$name" || fail "copy failed"
    safe_tree "$stage/$name" && same_tree "$olddata/$name" "$stage/$name" || fail "copied data did not verify"
    chown_tree "$stage/$name" "$new_uid:$new_uid" || fail "cannot set owner of migrated data"
    fix_modes "$stage/$name"
  fi
done
for name in shared_prefs databases files; do
  [ ! -d "$newdata/$name" ] || rmdir "$newdata/$name" || fail "new app data changed"
  if [ -d "$stage/$name" ]; then
    mv "$stage/$name" "$newdata/$name" || fail "cannot place migrated data"
    same_tree "$olddata/$name" "$newdata/$name" || fail "placed data did not verify"
  fi
done
mkdir -p "$newdata/files"
chown "$new_uid:$new_uid" "$newdata/files"
chmod 700 "$newdata/files"
if [ "$new_disabled" -eq 0 ]; then pm enable "$new" >/dev/null || fail "cannot enable new app"; new_changed=0; fi
# Persist every verified file before publishing the marker to another process.
sync
echo ok > "$marker.tmp"
chown "$new_uid:$new_uid" "$marker.tmp"
chmod 600 "$marker.tmp"
mv "$marker.tmp" "$marker"
sync
committed=1
rm -f "$journal/old-enabled" "$journal/new-enabled"
rmdir "$journal" 2>/dev/null || :
rmdir "$stage" 2>/dev/null || :
echo "taximeter migration: copied and verified; legacy package retained disabled"
