package com.joe.dating.domain.photoroast;

/**
 * Storage for photo-roast shares the user chose to publish.
 * Scoring itself still keeps no photo.
 */
public interface PhotoRoastShareStore {
  void put(String token, byte[] jpeg, String json, long expiresAt);
  ShareRecord get(String token);
  byte[] photo(String token);
  void delete(String token);
  int count();
  void deleteExpired(long now);

  final class ShareRecord {
    public final String json;
    public final long expiresAt;
    public ShareRecord(String json, long expiresAt) {
      this.json = json;
      this.expiresAt = expiresAt;
    }
  }
}
