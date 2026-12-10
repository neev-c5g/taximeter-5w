#!/system/bin/sh
# HMG may install asynchronously or re-enable retained legacy APKs on toggle.
# Reconcile periodically; the migrator never disables an active legacy trip.
while :; do
  sh "$HMGAPI_MOD_DIR/svc/migrate.sh" || :
  sleep 15
done
