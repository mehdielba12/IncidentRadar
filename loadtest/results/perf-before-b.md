# Read endpoints with 7 days of data (before-b)

29,574,596 requests, 412,887 logs, 510,190 per-minute rollups.
Each request sent 5 times, worker running. Times in ms.

| Endpoint | Median | Worst |
|----------|-------:|------:|
| Service map, 15 min | 72127 | 77821 |
| Service map, 24 h | 7769 | 29963 |
| Incident timeline | 314 | 2194 |
| Incident replay | 1148 | 1590 |
| Incident impact (post-mortem) | 366 | 488 |
| Related incidents | 342 | 355 |
| SLOs (28 days) | 357 | 2290 |
| Error budget history (28 days) | 264 | 623 |
