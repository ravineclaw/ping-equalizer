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

The mod can add up to 400 ms. It can't lower your ping. It turns itself off whenever you join or leave a server.

## Fair play

- Every change you make is announced in public chat, so nobody can change their ping in secret. If your chat is set to commands only, the mod refuses to change anything.
- Servers can turn the mod off and ask what it is set to.
- Some servers don't allow added latency. Check the rules before you use it.

## How it works

The mod adds a handler to Minecraft's Netty pipeline. It holds each packet for a set time before passing it on, with half the delay on outgoing packets and half on incoming ones.

In `total` mode, the mod keeps measuring your ping and subtracts the delay it added to find your real base ping. It smooths that value to ignore spikes, then moves the delay towards the target.

## For server owners

The mod registers three custom payloads:

| Payload | Direction | Fields |
|---|---|---|
| `ravenclawspingequalizer:control` | Server to client | `boolean enabled` |
| `ravenclawspingequalizer:state_query` | Server to client | `varint requestId` |
| `ravenclawspingequalizer:state_response` | Client to server | `varint requestId`, `boolean serverEnabled`, `string mode`, `varint currentDelayMs`, `varint basePingMs`, `varint totalPingMs` |

`mode` is `off`, `add` or `total`. Sending `control` with `false` turns the mod off and blocks its commands until you send `true` or the player reconnects.

## Building

| Branch | Minecraft | Java |
|---|---|---|
| `26.x` | 26.1 to 26.3 | 25 |
| `1.21.x` | 1.21 to 1.21.11 | 21 |

```bash
./gradlew build
```

The jar is written to `build/libs/`.

## License

[MIT](LICENSE.txt)
