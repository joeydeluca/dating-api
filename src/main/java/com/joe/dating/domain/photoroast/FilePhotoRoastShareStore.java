package com.joe.dating.domain.photoroast;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Local/preview store. Production should use a dedicated private bucket,
 * not the profile-photo bucket and not trojan-faces.
 */
public class FilePhotoRoastShareStore implements PhotoRoastShareStore {
  private final File dir;

  public FilePhotoRoastShareStore(File dir) {
    this.dir = dir;
    if (!dir.exists() && !dir.mkdirs()) {
      throw new IllegalStateException("Could not create photo roast share directory");
    }
  }

  public void put(String token, byte[] jpeg, String json, long expiresAt) {
    try {
      Files.write(photoFile(token).toPath(), jpeg);
      Files.write(metaFile(token).toPath(), (expiresAt + "\n" + json).getBytes(StandardCharsets.UTF_8));
    } catch (Exception e) {
      delete(token);
      throw new IllegalStateException("Could not store the shared roast");
    }
  }

  public ShareRecord get(String token) {
    try {
      File meta = metaFile(token);
      if (!meta.isFile()) return null;
      String raw = new String(Files.readAllBytes(meta.toPath()), StandardCharsets.UTF_8);
      int nl = raw.indexOf('\n');
      if (nl < 1) return null;
      long expires = Long.parseLong(raw.substring(0, nl).trim());
      return new ShareRecord(raw.substring(nl + 1), expires);
    } catch (Exception e) {
      return null;
    }
  }

  public byte[] photo(String token) {
    try {
      File photo = photoFile(token);
      if (!photo.isFile()) return null;
      return Files.readAllBytes(photo.toPath());
    } catch (Exception e) {
      return null;
    }
  }

  public void delete(String token) {
    photoFile(token).delete();
    metaFile(token).delete();
  }

  public int count() {
    File[] files = dir.listFiles();
    if (files == null) return 0;
    int n = 0;
    for (File f : files) if (f.getName().endsWith(".json")) n++;
    return n;
  }

  public void deleteExpired(long now) {
    File[] files = dir.listFiles();
    if (files == null) return;
    for (File f : files) {
      String name = f.getName();
      if (!name.endsWith(".json")) continue;
      String token = name.substring(0, name.length() - 5);
      ShareRecord rec = get(token);
      if (rec == null || rec.expiresAt <= now) delete(token);
    }
  }

  private File photoFile(String token) { return new File(dir, token + ".jpg"); }
  private File metaFile(String token) { return new File(dir, token + ".json"); }
}
