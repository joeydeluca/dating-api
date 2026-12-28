package com.joe.dating.domain.photoroast;

import com.amazonaws.regions.Region;
import com.amazonaws.regions.Regions;
import com.amazonaws.services.s3.AmazonS3;
import com.amazonaws.services.s3.AmazonS3Client;
import com.amazonaws.services.s3.model.ObjectListing;
import com.amazonaws.services.s3.model.ObjectMetadata;
import com.amazonaws.services.s3.model.S3Object;
import com.amazonaws.services.s3.model.S3ObjectSummary;
import com.amazonaws.util.IOUtils;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

/**
 * Private-object store for shared roast photos. Objects are not public-read;
 * the API is the only reader. The bucket must be a new dedicated bucket.
 */
public class S3PhotoRoastShareStore implements PhotoRoastShareStore {
  private final String bucket;
  private final AmazonS3 s3;

  public S3PhotoRoastShareStore(String bucket) {
    this.bucket = bucket;
    this.s3 = new AmazonS3Client();
    this.s3.setRegion(Region.getRegion(Regions.US_EAST_1));
  }

  public void put(String token, byte[] jpeg, String json, long expiresAt) {
    putBytes(key(token, ".jpg"), jpeg, "image/jpeg");
    String meta = expiresAt + "\n" + json;
    putBytes(key(token, ".json"), meta.getBytes(StandardCharsets.UTF_8), "application/json");
  }

  public ShareRecord get(String token) {
    byte[] raw = getBytes(key(token, ".json"));
    if (raw == null) return null;
    String text = new String(raw, StandardCharsets.UTF_8);
    int nl = text.indexOf('\n');
    if (nl < 1) return null;
    try {
      return new ShareRecord(text.substring(nl + 1), Long.parseLong(text.substring(0, nl).trim()));
    } catch (Exception e) {
      return null;
    }
  }

  public byte[] photo(String token) {
    return getBytes(key(token, ".jpg"));
  }

  public void delete(String token) {
    try { s3.deleteObject(bucket, key(token, ".jpg")); } catch (Exception e) {}
    try { s3.deleteObject(bucket, key(token, ".json")); } catch (Exception e) {}
  }

  public int count() {
    int n = 0;
    ObjectListing listing = s3.listObjects(bucket, "shares/");
    while (true) {
      for (S3ObjectSummary s : listing.getObjectSummaries()) {
        if (s.getKey().endsWith(".json")) n++;
      }
      if (!listing.isTruncated()) break;
      listing = s3.listNextBatchOfObjects(listing);
    }
    return n;
  }

  public void deleteExpired(long now) {
    ObjectListing listing = s3.listObjects(bucket, "shares/");
    while (true) {
      for (S3ObjectSummary s : listing.getObjectSummaries()) {
        String key = s.getKey();
        if (!key.endsWith(".json")) continue;
        String token = key.substring("shares/".length(), key.length() - 5);
        ShareRecord rec = get(token);
        if (rec == null || rec.expiresAt <= now) delete(token);
      }
      if (!listing.isTruncated()) break;
      listing = s3.listNextBatchOfObjects(listing);
    }
  }

  private void putBytes(String key, byte[] bytes, String type) {
    ObjectMetadata meta = new ObjectMetadata();
    meta.setContentLength(bytes.length);
    meta.setContentType(type);
    s3.putObject(bucket, key, new ByteArrayInputStream(bytes), meta);
  }

  private byte[] getBytes(String key) {
    S3Object obj = null;
    try {
      obj = s3.getObject(bucket, key);
      return IOUtils.toByteArray(obj.getObjectContent());
    } catch (Exception e) {
      return null;
    } finally {
      if (obj != null) try { obj.close(); } catch (Exception e) {}
    }
  }

  private static String key(String token, String ext) {
    return "shares/" + token + ext;
  }
}
