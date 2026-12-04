# STS1 Gen-3 Multi-Character Benchmark Report

- **Java**: `1.8.0_144`
- **Budget**: `3500ms` per fight (4 isolated real-engine workers)
- **Encounters**: 8 across all 4 characters (Ironclad, Silent, Defect, Watcher)

## Profile: `OLD_Homogeneous_Defensive`

| Encounter | Character | Result | HP Loss | Net HP | Potions | Turns | Nodes | Nodes/s | Winning Core |
|---|---|---|---:|---:|---:|---:|---:|---:|---|
| Silent-A14-GremlinNob | THE_SILENT | **NO-WIN** | 0 | 0 | 1 | 11 | 16551 | 3321 | W1 (BAL) |
| Silent-A20-Sentries | THE_SILENT | **WIN** | 4 | 13 | 1 | 9 | 20032 | 5527 | W2 (BAL) |
| Ironclad-A20-Guardian | IRONCLAD | **NO-WIN** | 17 | 17 | 0 | 16 | 22803 | 5703 | W0 (BAL) |
| Ironclad-A20-BookOfStabbing | IRONCLAD | **WIN** | 3 | 0 | 0 | 6 | 18773 | 5157 | W0 (BAL) |
| Defect-A15-Hexaghost | DEFECT | **WIN** | 24 | 17 | 0 | 14 | 22225 | 5556 | W0 (BAL) |
| Watcher-A12-Lagavulin | WATCHER | **WIN** | 0 | 0 | 0 | 5 | 899 | 1050 | W0 (BAL) |
| Watcher-A20-GremlinNob | WATCHER | **WIN** | 7 | 7 | 0 | 4 | 27045 | 7072 | W0 (BAL) |
| Defect-A20-Lagavulin | DEFECT | **WIN** | 0 | 0 | 0 | 10 | 4961 | 2496 | W1 (BAL) |

**Summary**: WinRate **6/8 (75.0%)** | Avg Win HP Loss `6.3` | Avg Win Net HP `6.2` | Avg Throughput `4952 nodes/s`

## Profile: `NEW_Heterogeneous_4Core`

| Encounter | Character | Result | HP Loss | Net HP | Potions | Turns | Nodes | Nodes/s | Winning Core |
|---|---|---|---:|---:|---:|---:|---:|---:|---|
| Silent-A14-GremlinNob | THE_SILENT | **WIN** | 12 | 26 | 1 | 9 | 14797 | 3810 | W1 (BAL) |
| Silent-A20-Sentries | THE_SILENT | **WIN** | 20 | 20 | 0 | 11 | 13411 | 3390 | W0 (BAL) |
| Ironclad-A20-Guardian | IRONCLAD | **NO-WIN** | 42 | 42 | 1 | 15 | 14500 | 3659 | W1 (BAL) |
| Ironclad-A20-BookOfStabbing | IRONCLAD | **WIN** | 3 | 0 | 0 | 6 | 13938 | 3542 | W0 (BAL) |
| Defect-A15-Hexaghost | DEFECT | **WIN** | 22 | 15 | 0 | 11 | 11334 | 2885 | W0 (BAL) |
| Watcher-A12-Lagavulin | WATCHER | **WIN** | 0 | 0 | 0 | 5 | 1362 | 1077 | W1 (BAL) |
| Watcher-A20-GremlinNob | WATCHER | **WIN** | 7 | 7 | 0 | 4 | 16859 | 4500 | W0 (BAL) |
| Defect-A20-Lagavulin | DEFECT | **WIN** | 8 | 8 | 0 | 6 | 13544 | 3431 | W0 (BAL) |

**Summary**: WinRate **7/8 (87.5%)** | Avg Win HP Loss `10.3` | Avg Win Net HP `10.9` | Avg Throughput `3485 nodes/s`

---
**Best Profile**: `NEW_Heterogeneous_4Core` (Wins **7/8**, Avg Win Net HP `10.9`)
