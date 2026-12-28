package com.joe.dating.domain.photorating;

/**
 * Photo-craft signals only. Sensitive Rekognition attributes such as age,
 * gender, and celebrity matches are never copied into this object.
 */
public class FaceSignals {
    public final boolean faceFound;
    public final int faceCount;
    public final float brightness;
    public final float sharpness;
    public final float faceWidth;
    public final float faceHeight;
    public final float faceLeft;
    public final float faceTop;
    public final float yaw;
    public final float pitch;
    public final float roll;
    public final boolean smile;
    public final boolean eyesOpen;
    public final String source;

    public FaceSignals(boolean faceFound, int faceCount, float brightness, float sharpness,
                       float faceWidth, float faceHeight, float faceLeft, float faceTop,
                       float yaw, float pitch, float roll, boolean smile, boolean eyesOpen,
                       String source) {
        this.faceFound = faceFound;
        this.faceCount = faceCount;
        this.brightness = brightness;
        this.sharpness = sharpness;
        this.faceWidth = faceWidth;
        this.faceHeight = faceHeight;
        this.faceLeft = faceLeft;
        this.faceTop = faceTop;
        this.yaw = yaw;
        this.pitch = pitch;
        this.roll = roll;
        this.smile = smile;
        this.eyesOpen = eyesOpen;
        this.source = source;
    }

    public static FaceSignals noFace(String source) {
        return new FaceSignals(false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, false, false, source);
    }
}
