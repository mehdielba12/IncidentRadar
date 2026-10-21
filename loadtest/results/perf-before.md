# Read endpoints with 7 days of data (before)

27,874,666 requests, 389,601 logs, 504,020 per-minute rollups.
Each request sent 5 times, worker running. Times in ms.

| Endpoint | Median | Worst |
|----------|-------:|------:|
| Dashboard overview, 1 h | 744 | 1247 |
| Dashboard overview, 24 h | 1635 | 2098 |
| Dashboard overview, 7 days | 16568 | 22783 |
| Service chart, 24 h | 1608 | 1853 |
| Service chart, 7 days | 2673 | 3733 |
| Error logs, 24 h | 368 | 1528 |
| Log text search, 7 days | 597 | 649 |
| Logs of one request id | 244 | 272 |
