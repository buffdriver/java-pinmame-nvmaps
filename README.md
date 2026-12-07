# Java samples for PinMAME NVRAM Maps

This project contains some Java code to parse NVRAM (`.nv`)
files from PinMAME, using 
- JSON-based mapping files from the [PinMAMENVRAM Maps](https://github.com/tomlogic/pinmame-nvram-maps)
- and [Superhac's Score Parser](https://github.com/superhac/pinmame-score-parser) .
- and https://www.pinemhi.com/ from DNA Disturber.
- and code and data converted from [PinRead](https://github.com/buffdriver/PinRead): Stern SPIKE-1 files (`SpikeParser`)
  and additional maps (`new NVRamMapParser("resources/pinread")`).


### Tomlogic's Pinball Memory Maps

https://github.com/tomlogic/pinmame-nvram-maps

This program makes use of content from the Pinball Memory Maps project.

## Requirements

The projects needs 
- Java 11
- Maven

## Setup

The NVRAM maps are included as a Git submodule under `maps/`. Clone the repository with submodules initialized:

```bash
git clone --recurse-submodules https://github.com/syd711/java-pinmame-nvmaps.git
```

## Updating the maps submodule

```bash
git pull --recurse-submodules    
```

## Building the project

```mvn clean install```

### Stern SPIKE-1 support

The native Java parser follows the MIT-licensed [PinRead shared-decoder baseline](https://github.com/buffdriver/PinRead/tree/baseline/spike1-shared-decoder) (commit `0396f39`). It supports eleven exact ROM identifiers: KISS, Ghostbusters and Game of Thrones (Pro/LE), Pabst Can Crusher, Whoa Nellie, Primus (`primus_103`), WrestleMania Pro (`wwe_135`) and Transformers The Pin (`tfcp_1018`).

- Primus uses the existing LKRAM ranked layout.
- WrestleMania uses numbered `/data/wwe-g1-1.35.0.r.*` files. Select the highest numeric valid revision, verify the file and populated record checksums, and expose Combo Champion when `parseAll` is enabled. Invalid newer revisions are logged and skipped; a valid empty latest revision is not replaced by older scores. Revision wraparound and live gameplay are not yet validated.
- Transformers uses the 64-byte ELG bridge EEPROM (device `0x8000`) in the S1ST v1 container's EEPROM section, not a file in its embedded filesystem. Five ranks at device offset 11 have three ASCII initials and an unsigned little-endian 32-bit score. Factory values were display-verified, but the game-level checksum and non-default scores remain unverified. The parser logs this limitation. Other ELG ROMs are not enabled.

The additional tests use synthetic saves only. The Java API, existing ranked-only behavior and native implementation are retained; no Python runtime or new dependency is required.
