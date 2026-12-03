# PinRead maps

Maps for ROMs that were previously only readable through `PINemHi.exe`. They use the
[Pinball Memory Maps](https://github.com/tomlogic/pinmame-nvram-maps) file format, with
addresses relative to the start of the `.nv` file, and are read with
`new NVRamMapParser("resources/pinread")`.

The layouts were converted from [PinRead](https://github.com/buffdriver/PinRead) 0.6.3
(MIT, see `LICENSE`).

VPin Studio ships this folder as `resources/pinread/pinread.zip`. ROMs covered by the Pinball Memory Maps
project are not included here.
