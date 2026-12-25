# Tests

`run.py` builds the mod and tests it in a real Fabric client connected to a real Paper server. It downloads everything it needs.

```bash
python tests/run.py 26.4.1                  # delay, server packets, switching and leaving on one version
python tests/run.py 26.x                    # the same on every 26.x version
python tests/run.py 1.21.11 --suite switch  # one suite, see --help for the others
python tests/run.py --release               # everything a release needs
```

It needs Python 3.10, Java 21 and Java 25. If Java isn't found, set `JAVA_HOME_21` and `JAVA_HOME_25`. To test 1.21.x, check out that branch next to this one:

```bash
git worktree add ../1.21.x 1.21.x
```

- A full run takes about 4.5 minutes per version. `--release` takes about 2 hours.
- Game windows open and close by themselves. Closing one fails that run.
- Leave the computer alone while it runs. The checks allow a few milliseconds, so heavy load can fail them. Look for `ticks` in `server.log` to see whether the test server lagged.
- Logs and results are in `tests/work/<version>-<suite>`. Downloads are kept in `tests/cache`, or in `PETEST_CACHE` if it is set.

## How it works

- `server-plugin` runs on Paper. It adds ping, jitter and lag spikes to the connection, tells the client which commands to run, and times packets on the network thread.
- `client-26.x` and `client-1.21.x` are small mods that run those commands and reconnect after leaving.
- `lagproxy.py` adds ping from outside the server for the `paper-bug` suite.

Paper 1.21 to 1.21.3 only answers pings on a tick, so the checks with jitter allow 10 ms there instead of 5 or 6.

Paper before 26.1.2 kicks players with a high ping when they switch servers, with or without this mod. The plugin works around that, and `--suite paper-bug` shows it.

The ping measurement also has unit tests, which run with `./gradlew test`.
