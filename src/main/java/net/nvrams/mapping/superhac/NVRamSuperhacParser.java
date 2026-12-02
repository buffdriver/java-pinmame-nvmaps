package net.nvrams.mapping.superhac;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import net.nvrams.mapping.NVRamParser;
import net.nvrams.mapping.NVRamScore;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 *
 */
@Service
public class NVRamSuperhacParser implements NVRamParser {
  private final static Logger LOG = LoggerFactory.getLogger(NVRamSuperhacParser.class);

  private String superhacMaps;

  private Map<String, NVRamMap> cacheMapForRom;


  public NVRamSuperhacParser(String superhacMaps) {
    this.superhacMaps = superhacMaps;

    try {
      ensureCacheMapForRom();
    }
    catch (FileNotFoundException e) {
      // the rom file may not be downloaded yet, it is loaded on first use
      LOG.warn("Superhac rom file not available yet, retrying on first use: {}", e.getMessage());
    }
    catch (IOException e) {
      LOG.info("Failed to initialize: {}", e.getMessage(), e);
    }
  }

  //@Override
  public Set<String> getSupportedRoms() {
    try {
      ensureCacheMapForRom();
      return cacheMapForRom.keySet();
    }
    catch (IOException ioe) {
      LOG.error("Cannot get supported NVRams: {}", ioe.getMessage());
      return Collections.emptySet();
    }
  }

  @Override
  public boolean isSupportedRom(String rom) {
    try {
      ensureCacheMapForRom();
      return cacheMapForRom.containsKey(rom);
    }
    catch (IOException ioe) {
      LOG.error("Cannot get supported NVRams: {}", ioe.getMessage());
      return false;
    }
  }

  @Override
  public List<String> getRaw(String rom, File nvRam, Locale locale) throws IOException {
    ensureCacheMapForRom();

    NVRamMap map = cacheMapForRom.get(rom);
    if (map != null) {
      byte[] data = Files.readAllBytes(nvRam.toPath());
      return map.getRaw(data, locale);
    }
    return null;
  }

  @Override
  public List<NVRamScore> parseNvRam(String rom, File nvRam, Locale locale, boolean parseAll) throws IOException {
    ensureCacheMapForRom();

    NVRamMap map = cacheMapForRom.get(rom);
    if (map != null) {
      byte[] data = Files.readAllBytes(nvRam.toPath());
      return map.parseScores(data, locale, parseAll);
    }
    return Collections.emptyList();
  }

  @Override
  public List<NVRamScore> parseRaw(String rom, List<String> lines, Locale locale, boolean parseAll) throws IOException {
    ensureCacheMapForRom();

    NVRamMap map = cacheMapForRom.get(rom);
    if (map != null) {
      return map.parseRaw(lines, locale, parseAll);
    }
    return Collections.emptyList();
  }


  //------------------------------

  private void ensureCacheMapForRom() throws IOException {
    if (cacheMapForRom == null) {
      File roms = new File(superhacMaps);
      LOG.info("Load cache of rom map from {}", roms.getAbsolutePath());
      if (!roms.exists()) {
        throw new FileNotFoundException(roms.getAbsolutePath() + " not found");
      }

      try (InputStream in = new FileInputStream(roms)) {
        ObjectMapper mapper = new ObjectMapper();
        cacheMapForRom = mapper.readValue(in, new TypeReference<Map<String, NVRamMap>>() {
        });
      }
      LOG.info("Rom Cache loaded with {} roms", cacheMapForRom.size());
    }
  }
}
