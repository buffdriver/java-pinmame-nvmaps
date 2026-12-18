# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Setup

The NVRAM maps from Tomlogic are included as a Git submodule under `maps/`. Clone with:

```bash
git clone --recurse-submodules https://github.com/syd711/java-pinmame-nvmaps.git
# To update later:
git pull --recurse-submodules
```

## Commands

```bash
mvn clean install                             # Build
mvn test                                      # Run all tests
mvn -Dtest=NVRamMapParserTest test            # Run a single test class
```

During `mvn` build, the `download-maven-plugin` fetches `roms.json` from the Superhac release (v1.0.3) into `resources/superhac/` at the `generate-resources` phase. This only downloads if the file does not already exist.

## Architecture

This library parses pinball machine NVRAM (`.nv`) binary files to extract high scores, audits, adjustments, and DIP switch settings. It supports four independent parsing backends behind a common `NVRamParser` interface (`net.nvrams.mapping`):

| Backend | Package | Data Source |
|---|---|---|
| **MapParser** | `net.nvrams.mapping.map` | JSON maps from [tomlogic/pinmame-nvram-maps](https://github.com/tomlogic/pinmame-nvram-maps) (the `maps/` submodule) |
| **SuperhacParser** | `net.nvrams.mapping.superhac` | `resources/superhac/roms.json` downloaded at build time |
| **PinemhiParser** | `net.nvrams.mapping.pinemhi` | pinemhi emulator text output, parsed by adapters |
| **SpikeParser** | `net.nvrams.mapping.spike` | Stern SPIKE-1 files, decoded in code (ported from PinRead) |

SPIKE-1: `SpikeContainer` reads the S1ST/S1NV filesystem, the numbered generations (`LKRAM`, `PIN_NVRAM`), CRC32 files and
NFI2 sections by chunk ID; `SpikeParser` (highscores, falls back to an older valid generation) and the experimental
`SpikeGameReader` (audits/last game, never falls back) build on it. Add new SPIKE readers on top of `SpikeContainer`.

`resources/pinread/` holds additional maps in the Tomlogic format, read by a second `NVRamMapParser` instance. Do not add maps to `resources/maps/`, it is a submodule.

### Core data flow

1. Caller provides a ROM name (e.g. `"afm_113b"`) and a `.nv` file path.
2. The parser locates the ROM's mapping definition (JSON or roms.json).
3. The `.nv` binary is loaded into a `SparseMemory` object, which handles endianness and byte-range reads.
4. Score/audit/adjustment definitions are walked; `ByteDecoders`, `EntryDecoders`, and `ScoreDecoders` translate raw bytes into typed values.
5. Results are returned as `List<NVRamScore>` (each entry has initials, score, label, position).

### Key classes

- `NVRamMap` — top-level model for a ROM's mapping (high scores, mode champions, adjustments, audits, checksums, DIP switches)
- `SparseMemory` — wraps the raw `.nv` byte array; knows the platform's endianness and provides typed reads
- `NVRamPlatform` — CPU/hardware platform record (endianness, address space)
- `NVRamScore` — a single decoded score entry
- `NvRamScoreDecoders` — registry that dispatches to the right decoder strategy for a given score type

### PinemhiParser adapters

Pinemhi outputs plain text; parsing is done by adapter classes under `net.nvrams.mapping.pinemhi.adapters`. Each adapter handles a distinct output format. `RawScoreParser` is the entry point for converting that text into `NVRamScore` objects.

### GUI and CLI tools

- **JavaFX app** (`net.nvrams.mapping.extracter`) — `App.java` launches `MainView.fxml`; `VpxService` manages VPX file I/O; `MainController` wires the UI to the parsers.
- **CLI tools** (`net.nvrams.mapping.tools`) — `NVRamToolDump`, `NVRamToolHexDump`, `NVRamExtractTool`, `NVRamParserCompareTool` for headless inspection and parser comparison.

## Guidance for AI assistants and external contributors (SPIKE-1 / PinRead work)

This section is written for any AI assistant (Claude, ChatGPT, ...) or contributor continuing the SPIKE-1 / PinRead
integration. Read it before proposing anything.

### What this library is, and who uses it

- This is a **parsing library**. Input: ROM name + `.nv` bytes. Output: typed values (scores, audits, adjustments).
  It has no runtime, no database, no players, no sessions and no network.
- The main consumer is **VPin Studio** (github.com/syd711/vpin-studio), maintained by the same owner. Studio already
  has a working achievement system: it reads audits at table launch and table exit, evaluates rules on the deltas, and
  owns players, sessions, unlocks, persistence, notifications and cloud sync. None of that needs to be redesigned.
- The goal of the SPIKE work is simply: **SPIKE-1 tables should deliver highscores and audit values the same way
  WPC/PinMAME tables do**, so the existing Studio features work for them too. That's it.

### Keep the effort proportional

The earlier PinRead review document (r8.9.9.5 "maintainer review") proposed far more than is wanted: shadow modes,
settlement journals, observation sources with capture epochs, game receipts, outbox dispatchers, transaction contracts,
staged cabinet acceptance plans, Python/SQLite transaction tests. This is out of proportion for a hobby project where
the worst case of a wrong value is a missed or extra achievement. Do **not** continue in that direction.

Do:
- Deliver small, reviewable PRs with **Java code and JUnit tests** against real `.nv` fixtures in `src/test/resources`.
- Build new SPIKE readers on top of `SpikeContainer` (container/generation/CRC/NFI2 section access is done and lives here —
  collaborate in this repo, don't fork it).
- Prefer data over code: if a SPIKE title can be described by a map in the Tomlogic format, put it in `resources/pinread/`
  so it is read through the normal `NVRamMapParser` path, instead of writing per-ROM Java.
- Expose plain results (e.g. audit label -> value) that Studio can diff between launch and exit. Return `null`/empty or
  throw a clear `IOException` for unknown ROMs, bad CRCs or unreadable generations; that is enough validation.
- Write readable Java (normal formatting, one statement per line, descriptive names). Dense one-liner code like parts of
  `SpikeGameReader` will be reformatted before merge.
- Keep the MIT attribution comment for code ported from PinRead.

Don't:
- Write review documents, proposals, acceptance plans or "decisions requested" lists. Ask short questions in the PR instead.
- Design VPin Studio internals (AchievementsService, transactions, player attribution, score-server protocol,
  notifications) from this repo. Those are the Studio maintainer's decisions and Studio already handles them.
- Add runtime concepts to this library: polling, file watching, journals, queues, live RAM observation, process lifecycle.
- Add flags/records whose only purpose is to say "not verified" (`achievementEligible() == false`,
  `playerIdentityVerified()`, `callerMustVerifyCaptureBoundaries()`, ...). If a value isn't reliable, don't expose it yet.
- Require executable/DLL fingerprints, map commit hashes or evidence archives to read a file. ROM name + file is the contract.
- Ship research DLLs, native code, Python tooling or SQL.
- Modify `resources/maps/` (Tomlogic submodule); upstream changes go to the Tomlogic repo.

### Open topic for the next contributor

Make SPIKE-1 audits available through the same API Studio uses for other tables (ideally via maps in
`resources/pinread/` read by `SpikeContainer` sections, chunk IDs `EDFEA13D` adjustments, `242B9532` audits,
`EE0420DD` scores), with tests for the ROM profiles already in `SpikeGameReader` (KISS, Ghostbusters, GoT, Whoa Nellie, Pabst; Primus has
none yet). Multiplayer attribution and live (in-game) evaluation
are explicitly out of scope until single-player launch/exit deltas work.

### Decoder package

`net.nvrams.mapping.decoder` contains the low-level decoding utilities and NVRam tool generators. Decoders are stateless and registered by type string, so adding support for a new encoding means adding a decoder implementation and registering it.
