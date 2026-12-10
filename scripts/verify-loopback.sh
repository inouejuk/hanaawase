#!/bin/bash
set -euo pipefail

# Called inside the CI runner's private network namespace after Maven and browser preparation.
ip -brief link
interfaces=$(ip -o link show | cut -d: -f2 | tr -d ' ')
if [[ $interfaces != lo ]]; then
  echo "Expected only the loopback link in the current network namespace: $interfaces" >&2
  exit 1
fi
ip -4 route show table all
ip -6 route show table all
if ip route get 192.0.2.1 || ip -6 route get 2001:db8::1; then
  echo 'Non-loopback network route is available' >&2
  exit 1
fi
bash ./mvnw -o -B -ntp -Pdistribution '-Dit.test=DistributionResourcesIT,DistributionProcessIT,DistributionBrowserIT' \
  failsafe:integration-test failsafe:verify
