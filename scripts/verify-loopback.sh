#!/bin/bash
set -euo pipefail

# Called inside the CI runner's private network namespace after Maven and browser preparation.
test "$(ls /sys/class/net | sort)" = lo
ip -brief link
ip -4 route show table all
ip -6 route show table all
if ip route get 192.0.2.1 || ip -6 route get 2001:db8::1; then
  echo 'Non-loopback network route is available' >&2
  exit 1
fi
bash ./mvnw -o -B -ntp -Pdistribution '-Dit.test=DistributionResourcesIT,DistributionProcessIT,DistributionBrowserIT' \
  failsafe:integration-test failsafe:verify
