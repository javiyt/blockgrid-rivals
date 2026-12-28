# BlockGrid Rivals · Rules of the Adventure edition

Pick a piece from the tray and place it to complete rows and columns. In Free mode you try to beat your record. In Adventure each victory adds a tile to an eight-part illustration. The daily challenge grants a calendar stamp. No timer, no purchases and no connection.

## Board and tray

- 8 × 8. Origin at the top left, (row, column) from 0 to 7. Display A–H for columns and 1–8 for rows. Shapes have a fixed orientation. The anchor is the top left corner of its box, even if that corner is empty.
- Three stable positions A, B and C, indices 0, 1 and 2. They can be used in any order. A used slot stays empty. Another batch is only dealt after spending the three pieces. The engine never reshuffles when previewing, rotating the screen or reopening the app.
- An occupied cell blocks. A gem is an occupied block. It is only collected when the cell is cleared. There is no gravity. The same engine serves the three modes.

## Catalog v1 and dealing

Each shape is encoded by rows separated by /, with X for occupied and dot for empty. The order of this table is part of the contract.

| Index | ID | Shape |
|---|---|---|
| 0 | dot | `X` |
| 1 | pairH | `XX` |
| 2 | pairV | `X/X` |
| 3 | trioH | `XXX` |
| 4 | trioV | `X/X/X` |
| 5 | elbow | `X./XX` |
| 6 | angle | `.X/XX` |
| 7 | square | `XX/XX` |
| 8 | tee | `XXX/.X.` |
| 9 | step | `.XX/XX.` |
| 10 | bar | `XXXX` |
| 11 | chair | `X./X./XX` |

## Free mode

Empty start, turn, points and streak at zero. Use an unsigned 32-bit state in a Long. For each draw compute `s = (1664525L * s + 1013904223L) and 0xffffffffL` and obtain `(s * 12L) / 4294967296L` by integer division. Each batch consumes three draws, in order A, B, C. Duplicates are allowed. With seed 0 the results are 2, 3 and 9. The app chooses the seed when creating a session. The record is the highest score reached in Free.

## Resolving a move

1. Validate session, phase, turn, slot, bounds and collisions. An invalid action returns a reason without spending piece, turn or streak. On release or tap, exactly the previewed position is confirmed.
2. Mark the piece, compute all complete rows and columns before emptying them and clear their union. If a gem belongs to two lines it is collected once.
3. Let n be the placed size and L the total number of lines. If L is zero, reset the streak to 0 and add n. If L is positive, increment the streak and add `n + 12 × L² + 4 × (streak − 1)`. Use Long. Combo means several lines in the same action. Streak means consecutive moves with at least one line. These are own scoring rules.
4. Consume the slot, advance turn and goals. An Adventure or Daily victory takes priority over any defeat. If nothing was won and the tray is empty, load the next one. If there are no more batches, lose. If no remaining piece fits in any position, lose even with free cells. Do not skip a stuck piece or advance the dealing.
5. Preserve on pause and keep the three modes separate. A finished game accepts no game inputs. Restarting a level restores its batches and board. In Free mode generate a new seed.

## Reference cases

- Square at (6,6) on an empty board adds 4. At (6,7) it is rejected. If only (0,0) is occupied, angle fits with anchor at (0,0).
- Prepare row 1 and column 5 full except (1,5), the rest empty. A dot at the intersection clears 15 cells, adds 49 from streak zero and leaves streak 1. If at another prepared position with streak 1 a pair closes a single line, it adds 18. A move without lines breaks the streak.
- On a checkerboard occupied where (r+c) is even, pairH, square and pairV are blocked. If a dot remains there is a move.
- L01 has six blocks in the top row. Piece A at G1 achieves the goal in one turn and adds 14. The reference solution uses the square at G1 and adds 16. Both must win.

## Included campaign

The `content/` folder contains `campaign.json`, `solutions.json` and `validate_levels.py`. Run `python3 content/validate_levels.py` to reproduce a victory per level without Android. The JVM test must validate the real engine independently. Only the campaign JSON is packaged as a game resource. The solutions are test data.

- Each level has id L01–L24, chapter 1–3, eight rows of eight characters (`.` free, `X` block, `*` gem), a finite trays list with triples of shape indices, goalLines and goalGems. Both thresholds are cumulative and must be met at the same time. Zero means the goal is satisfied from the start. Victory is immediate.
- The solutions contain actions [slot, row, column] zero-based. Slots keep their index in each batch. Other solutions are not restricted. The test checks viability, without guaranteeing difficulty or optimality.
- L01–08, "Dawn", teach closing lines. L09–16, "Garden", require extracting gems. L17–24, "Observatory", demand both goals. At the start only L01 is available. Each first campaign victory opens the next level and adds the tile for that position. Repeating levels and saving the best score per level is allowed.
- Local daily challenge. For a calendar date use floorMod(date.toEpochDay(),24) as the zero-based level index. Open the horizontally mirrored variant. Mirror the board and the geometry of each piece within its box, even if the new orientation does not exist in the catalog. Mirrored anchor (r, 8−c−width). The challenge does not unlock levels. One stamp per date, with no penalty for missing a day. If the day changes during a game the start date is respected. When it ends the current challenge is offered. Infinite content is not promised.

## Interface

Home screen with Free, Adventure and Daily challenge. In portrait use header, board and tray. In landscape place the controls to the side. Highlight the validity of the destination with shape and color. Keep the finger away from the preview, offer placement by taps and accessible controls. Own mosaic art, brief effects and reduced motion. The beta is distributed only for local testing.

## Local Duel

The fourth mode reuses Adventure with two independent boards. See [Duel rules](DUELS.md). The three single-player modes keep working without a network.
