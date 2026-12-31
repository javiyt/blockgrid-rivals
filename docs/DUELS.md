# BlockGrid Rivals · Local Duel for two

## How it is played

1. One person enters **Local Duel**, picks a connection and presses **Create room**. The other selects **Join**. The connection is verified on both phones and the host admits a single person.
2. The host proposes a level from the 24 available or the daily challenge. Both see the level, the goals, the available batches and the tie-break rules. Any level can be chosen without altering personal unlocks.
3. When both press **Ready**, a three-second countdown appears. Each person plays at their own pace on their own copy of the 8×8 board. Drag, preview, taps and Adventure rules are preserved. No gestures are sent and neither waits for the other to play in order to place another piece.
4. Both people receive the same trays in the same order. Within each tray they can choose different pieces and positions. Each player sees their points, the rival's confirmed points and both progress metrics. The rival's screen and its moves stay hidden in the interface.
5. Each board closes when the goals are met, the pieces run out or there are no moves left. Whoever finishes waits. A final screen shows the points, the goal, the lines, the gems and the reason for the result. A rematch can be requested, the level changed or exited.

## Proposed rules

| Situation | Result |
|---|---|
| Only one person solves the challenge | Whoever solves it wins, even with fewer points |
| Both solve it | The higher score wins |
| Both solve it with the same score | Draw |
| Neither solves it | No winner. Offer a retry |
| One person forfeits during the game and the other confirms receipt | Victory by abandonment, separate from the score result |
| The connection drops and does not recover | Game interrupted, no victory awarded |

There is no play time limit, no speed bonus and no latency penalty. The formula and the immediate end by goals of docs/RULES.md apply. The rival's score is provisional until both verify the close. Duels do not change Free records, campaign progression, individual sessions, mosaics or daily stamps.

**Acceptance test with two phones.** In L01, the top row has six occupied cells. Phone A drags the horizontal pair to G1 and wins 14 points. B uses the square at G1 and gets 16. Both complete a line and B wins, even though A finished first. Repeat swapping the host and then using the pair on both phones to check a draw.

## Technical design

- Keep `:engine` pure. Add `:duel` in Kotlin/JVM, dependent on `:engine`, for rules, messages and states of two participants. `:app` adapts Android and Compose, permissions, discovery and transport. The engine and the protocol must be testable without radios or emulator.
- A room coordinator defines the challenge and the exit, but both phones recompute the two boards from actions. Each player produces only their own moves. The rival validates the sequence with the engine, without trusting sent points. This design detects discrepancies and illegal moves, without promising protection against modified applications.
- Planned room phases: connection, confirmation, proposal, preparation, countdown, game, link pause, check, result and close. The phase of each board is independent. A finished player stays connected to validate the other.
- Immutable challenge with protocol version, rules and catalog version, round ID, level, mirrored variant, origin date if applicable and SHA-256 fingerprint of the effective definition. Compute with the standard library over a documented canonical UTF-8 format with test vectors. Include geometries, board with gems, order of all batches, goals and scoring version. Both load local content and reject differences before playing. For the daily challenge use the date set by the host and show it on both phones.
- A room admits two players. Random session and round identifiers. Create a new round with each rematch. Do not accept old messages nor allow replacing a participant mid-game. The room creator and the owner of a Wi-Fi Direct group can be different people.

## Canonical challenge bytes

The `:duel` module of docs/tasks/T29.md implements the challenge above with `ChallengeSpec`. Its effective content encodes to a canonical UTF-8 text: LF-separated lines, exactly one trailing LF, decimal ASCII integers and no spaces, comments or locale. The fingerprint is the SHA-256 of those bytes (JDK standard library), rendered as 64 lowercase hex characters. The text carries:

| Line | Content |
|---|---|
| `bgrd-challenge:1` | format marker of the grammar |
| `protocol:1` | duel protocol version (docs/DUELS.md «Protocol v1») |
| `scoring:1` | scoring formula version (docs/RULES.md, T07) |
| `catalog:1` | campaign document version (T12) |
| `level:` | level ID, restricted to `[A-Za-z0-9_-]+` |
| `shapes:` | geometries joined by commas, in the contractual order of the catalog |
| `board:` | exactly eight lines, rows 0–7 as written, gems included |
| `batch:` | one line per batch, file order preserved, piece indices joined by commas |
| `goals:` | cumulative line and gem goals |

Excluded by design: the round ID, the host/creator role and the dates (the daily variant is out of the T29 scope). Changing the round ID never changes the fingerprint nor the initial state, so swapping who creates the room does not alter the winner. The level ID restriction and the rule that a geometry cannot contain the separator characters (`\n`, `:` or `,`) keep the grammar unambiguous against crafted content. The fingerprint is a consistency check between the two phones (reject differences before playing); it is not authentication and promises no protection against modified applications.

**Test vectors** (pinned in `ChallengeSpecTest`; recompute with `printf '%s' "$canonical" | shasum -a 256` if the content ever changes).

Fixture level `T29` (hand-built, catalog v1, board `..*.....` on row 0 and seven empty rows, batches `[0,1,2]` and `[3,4,5]`, goals 1 line / 0 gems):

```
bgrd-challenge:1
protocol:1
scoring:1
catalog:1
level:T29
shapes:X,XX,X/X,XXX,X/X/X,X./XX,.X/XX,XX/XX,XXX/.X.,.XX/XX.,XXXX,X./X./XX
board:..*.....
board:........
board:........
board:........
board:........
board:........
board:........
board:........
batch:0:0,1,2
batch:1:3,4,5
goals:1,0
```

SHA-256 fingerprint: `ba08a2047c877f79e87370cf908497a7c24611e291d6d65a2bf88ed22c75c9d0`.

Real level `L01` of content/campaign.json (board `XXXXXX..` on row 0 and seven empty rows, batches `[1,7,5]` and `[5,5,11]`, goals 1 line / 0 gems):

```
bgrd-challenge:1
protocol:1
scoring:1
catalog:1
level:L01
shapes:X,XX,X/X,XXX,X/X/X,X./XX,.X/XX,XX/XX,XXX/.X.,.XX/XX.,XXXX,X./X./XX
board:XXXXXX..
board:........
board:........
board:........
board:........
board:........
board:........
board:........
batch:0:1,7,5
batch:1:5,5,11
goals:1,0
```

SHA-256 fingerprint: `753226ac3a4a4da66b7e616f10e10ed3e13491e617a5e4e884b736ee5e1777e7`.

## Protocol v1

Separate the transport from the logic. Use a bidirectional byte channel with cancelable reads and writes. For each frame, four-byte integer length in network order and UTF-8 JSON of up to 16 KiB. Reject zero size, excess, truncated data and impossible fields. Do not deserialize arbitrary objects. A single bounded write queue per channel. I/O waits stay off the main thread.

| Messages | Behavior |
|---|---|
| HELLO, ACCEPT, REJECT | Negotiate version and roles. The player identity is bound to the admitted channel |
| OFFER, READY, START | Propose the challenge, confirm the same fingerprint and launch a single countdown. Changing the proposal clears both readies |
| MOVE, ACK | Move with round, player, sequence from 1, slot 0–2, row and column 0–7. Confirm the largest applied prefix per player |
| PING, PONG, RESUME | Detect loss, exchange prefixes and recover pending actions of the same session |
| FINISH, RESULT, RESULT_ACK | Verify the end of each board, resolve the duel and compare the canonical result before presenting it as confirmed |
| REMATCH, FORFEIT, LEAVE | Request another game, register an express surrender or close the room outside the game |

Keep the history in memory during the room. An invalid local action does not generate a MOVE. Identical duplicates receive an ACK without reapplying. A future sequence requests the pending prefix. Two different actions with the same number cause a pause for discrepancy. Replay actions per player, independently of the order between players. The close includes both last numbers and the fingerprints of the histories. If confirmation is missing, show a pending result or interruption, without adjudicating by silence.

In the foreground emit a heartbeat every 3 s when there is no traffic. After 10 s without receiving anything, a channel error or an explicit pause for going to the background, suspend inputs and give 30 s of recovery. On return use the same channel or revalidate the same participant, resend from the last ACK and compare reconstructed states before continuing. Treat clocks with local monotonic time. If the process dies or recovery fails, cancel without victory. The limits are configurable and tested with a simulated clock. Do not keep a permanent discovery service.

## Connections and permissions

| Option | Intended use | Proposed implementation |
|---|---|---|
| Shared WiFi | Two phones connected to the same router, even without Internet access | NSD/DNS-SD and TCP with a dynamic port. Allow local IP and port if discovery fails |
| Classic Bluetooth | Two phones previously paired in Android settings | Secure RFCOMM, shared application UUID, no scanning nor own advertising |
| Wi-Fi Direct | Two compatible devices nearby, without a router | WifiP2pManager and TCP. The group owner listens on a documented application port and the client uses groupOwnerAddress |

- Open connections only when entering Duel. The other modes work with permissions denied and radios off. Bluetooth and Wi-Fi Direct are optional capabilities. Do not include backend, analytics, accounts or global matchmaking.
- On shared WiFi check the local network and avoid going out through mobile data. The INTERNET socket permission does not imply dependence on the Internet. Check ACCESS_LOCAL_NETWORK for Android 17 and target 37 or above when using broad LAN access. Verify the concrete requirements of each operation and SDK in the official documentation. A guest network can isolate clients. Manual IP does not fix that isolation.
- On Bluetooth request BLUETOOTH_CONNECT from API 31 when applicable and declare scoped legacy permissions up to API 30. The path of already paired devices avoids discovering new ones. Do not call scanning or scan-cancellation APIs without their permissions.
- For Wi-Fi Direct check compatibility, network and WiFi permissions, NEARBY_WIFI_DEVICES on Android 13+ with applicable target and ACCESS_FINE_LOCATION on earlier versions when applicable. Apply neverForLocation only if truthful. Consider the system location requirements to discover peers. Do not assume one modalities permission covers the others.
- Protect IP channels with TLS through maintained libraries. For the first encounter use an identity verification between both devices backed by a library or a standard pairing mechanism. One option is to verify in person the full fingerprints of both certificates before sending game data and fix them for the room. Do not disable global validation nor use the room name as authentication. RFCOMM must use the system secure link. Do not publish personal names, tokens, permanent addresses or solutions in announcements or logs.

## Official references for implementation

- [NSD discovery](https://developer.android.com/develop/connectivity/wifi/use-nsd) and [local network access](https://developer.android.com/privacy-and-security/local-network-permission).
- [Bluetooth and permissions](https://developer.android.com/develop/connectivity/bluetooth/bt-permissions) and [RFCOMM connections](https://developer.android.com/develop/connectivity/bluetooth/connect-bluetooth-devices).
- [Wi-Fi Direct](https://developer.android.com/develop/connectivity/wifi/wifip2p).

## Minimum manual test matrix

Repeat with LAN, Bluetooth and Wi-Fi Direct. Note the two models, Android versions, app version, roles, network context, steps, results on A and B and limitations. For each row use "pass", "fail" or "pending". A simulator does not certify physical connectivity.

| Test | Preparation | Expected result |
|---|---|---|
| Basic duel | L01, A uses the pair and B the square at G1 | 14–16 and B wins on both screens |
| Draw | Both use the L01 pair at G1 | 14–14 and draw |
| Host swap | Swap the roles of the first test without changing pieces | The square player wins again |
| Combined level | L17, repeat the test route on both at different paces | Same goals and final draw |
| Recovery | Cut after a MOVE and recover before the limit | The move is not duplicated |
| Prolonged cut | Exhaust the recovery period | No automatic victory |
| Incompatibility | Different test catalog or older protocol | Reported before starting |
| Daily content | Different local dates and midnight | Both use the fixed proposal |
| Isolation | Deny permissions, cancel room, open Free and Adventure | The individual game works |
| Lifecycle | Rotate, return from background, rematch and exit | No second room, old messages nor active listeners |
