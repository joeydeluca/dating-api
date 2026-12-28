package com.joe.dating.domain.photorating;

public interface PhotoFaceAnalyzer {
    FaceSignals analyze(byte[] imageBytes);
}
