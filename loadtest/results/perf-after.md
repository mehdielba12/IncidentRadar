# Read endpoints with 7 days of data (after)

29,780,262 requests, 415,672 logs, 510,930 per-minute rollups.
Each request sent 5 times, worker running. Times in ms.

| Endpoint | Median | Worst |
|----------|-------:|------:|
| Dashboard overview, 1 h | 102 | 107 |
| Dashboard overview, 24 h | 71 | 91 |
| Dashboard overview, 7 days | 512 | 580 |
| Service chart, 24 h | 57 | 65 |
| Service chart, 7 days | 81 | 88 |
| Error logs, 24 h | 29 | 34 |
| Log text search, 7 days | 104 | 372 |
| Logs of one request id | 13 | 17 |
| Service map, 15 min | 25 | 35 |
| Service map, 1 h | 24 | 52 |
| Service map, 24 h | 17 | 18 |
| Incident timeline | 55 | 83 |
| Incident replay | 80 | 87 |
| Incident impact (post-mortem) | 224 | 237 |
| Related incidents | 187 | 261 |
| SLOs (28 days) | 299 | 416 |
| Error budget history (28 days) | 27 | 41 |
