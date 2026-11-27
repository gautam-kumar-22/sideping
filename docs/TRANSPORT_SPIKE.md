# Transport Feasibility Spike — Plan

Goal: choose the first `PeerTransport` implementation using evidence from
physical devices, not assumptions. Time-box: ~1–2 weeks.

## Candidates

| Transport | Pros | Cons / risks |
|---|---|---|
| Nearby Connections (P2P_CLUSTER) | Handles BLE+Wi-Fi upgrade, simple API, M-to-N topology | Requires Google Play services (excludes de-Googled devices); opaque radio behaviour; endpoint names visible to everyone scanning |
| BLE (GATT + advertising) | AOSP, low power, fine-grained control over advertisement payload (rotating IDs) | Low throughput, MTU limits, OEM GATT bugs, connection count limits |
| Wi-Fi Direct | High throughput | Group-owner model, user prompts on some OEMs, poor multi-group support |
| Wi-Fi Aware (NAN) | Good discovery + data paths without AP | Hardware support is patchy (check `PackageManager.FEATURE_WIFI_AWARE`) |

## Spike app

A throwaway debug build flavour (`spike`) implementing `PeerTransport` for each
candidate behind the same interface, plus a test screen that logs metrics to a
local CSV (no plaintext user data).

## Measurements (per transport, per device pair)

1. Discovery time to first sighting (screen on / screen off / app backgrounded).
2. Connection success rate over 50 attempts.
3. Max simultaneous connections before failure.
4. Throughput for 1 KB, 64 KB, 1 MB payloads.
5. Reconnection time after a forced disconnect and after walking out of range.
6. Battery drain over 60 min advertising + discovering (Battery Historian).
7. Behaviour under Doze, battery saver, and process death.
8. Permissions required per API level (26, 29, 31, 33, 34, 36).
9. What a passive scanner can see in advertisements (privacy).

## Device matrix (minimum)

At least 4 physical devices, ≥3 manufacturers (e.g. Pixel, Samsung, Xiaomi or
OnePlus, Motorola), covering Android 10, 12, 14 and 15/16, and at least one
device without Google Play services if available.

## Exit criteria

A short report (`docs/TRANSPORT_SPIKE_RESULTS.md`) with the measured table,
a recommendation, and the permissions/foreground-service implications. The
owner approves the choice before Stage 2.
