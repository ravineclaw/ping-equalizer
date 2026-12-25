# Ravenclaw's Ping Equalizer

A client-side Fabric mod that adds real network delay to your connection, so two players with different pings can fight on equal terms.

If you have 10 ms and your opponent has 100 ms, run `/pe total 100` and the mod holds your ping at about 100 ms. The delay applies to your actual packets, so the server sees the higher ping too.

Download on [Modrinth](https://modrinth.com/mod/ravenclaws-ping-equalizer). Requires [Fabric API](https://modrinth.com/mod/fabric-api).

## Commands

`/pe` is short for `/pingequalizer`.

| Command | What it does |
|---|---|
| `/pe add <ms>` | Adds a fixed delay on top of your normal ping |
| `/pe total <ms>` | Adjusts the delay to hold your total ping at a target |
| `/pe status` | Shows the current mode, your base ping and the added delay |
| `/pe off` | Turns the delay off |

The mod can add up to 400 ms. It can't lower your ping. It turns itself off whenever you leave a server or get moved to another one. If it was on during a move, it tells you in chat. Only you see that message.

## Fair play

- Every change you make is announced in public chat, so nobody can change their ping in secret. If your chat is set to commands only or hidden, the mod refuses to change anything.
- Servers can turn the mod off and ask what it is set to.
- Some servers don't allow added latency. Check the rules before you use it.

## How it works

The mod adds a handler to Minecraft's Netty pipeline. It holds each packet for a set time before passing it on, with half the delay on outgoing packets and half on incoming ones.

While it is on, the mod measures your real ping about 12 times a second. It times when a ping leaves and when the reply arrives, both outside the delay, so the added delay never affects the result. In `total` mode, it ignores spikes and adds whatever is missing to reach your target.

## For server owners

The mod uses five custom payloads in the `ravenclawspingequalizer` namespace:

| Payload | Direction | Fields |
|---|---|---|
| `hello` | Client to server | `varint protocolVersion`, `string modVersion`, `varint maxAddedDelayMs` |
| `state_update` | Client to server | `boolean serverEnabled`, `string mode`, `varint targetMs`, `varint currentDelayMs`, `varint basePingMs`, `varint totalPingMs` |
| `control` | Server to client | `boolean enabled` |
| `state_query` | Server to client | `varint requestId` |
| `state_response` | Client to server | `varint requestId`, `boolean serverEnabled`, `string mode`, `varint currentDelayMs`, `varint basePingMs`, `varint totalPingMs` |

`hello` and `state_update` need version 1.6 or newer.

- The client sends `hello` to every server, once per join, including after a proxy moves the player to another server. `protocolVersion` is `2`.
- The client only sends `state_update` to servers that support the mod. A server shows that by registering the channel, for example with `registerIncomingPluginChannel` on Paper, or by sending `control` or `state_query`.
- `state_update` is sent right after joining, whenever the mode, target or `serverEnabled` changes, and after every `control`. Changes to only the measured ping or delay are sent at most once per second.
- `mode` is `off`, `add` or `total`. `targetMs` is the amount set with `/pe add` or `/pe total`.
- In `state_update`, `basePingMs` and `totalPingMs` are `-1` while the mod is off or hasn't measured the ping yet. In `state_response` they count an unmeasured ping as `0`.
- Sending `control` with `false` turns the mod off and blocks its commands until you send `true` or the player joins again.

## Building

| Branch | Minecraft | Java |
|---|---|---|
| `26.x` | 26.1 to 26.4.1 | 25 |
| `1.21.x` | 1.21 to 1.21.11 | 21 |

```bash
./gradlew build
```

The jar is written to `build/libs/`. This also runs the unit tests. The tests that run the mod in the game are described in [tests](tests/README.md).

To release, update `mod_version` on both branches, run `python tests/run.py --release`, then `python tools/release.py notes.md`.

## License

[MIT](LICENSE.txt)
