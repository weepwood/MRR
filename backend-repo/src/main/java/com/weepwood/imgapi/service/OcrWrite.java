package com.weepwood.imgapi.service;

final class OcrWrite {
    private OcrWrite() {}

    // A missed write must roll back its stage and leave recovery to the lease owner.
    static final class MissedWrite extends IllegalStateException {
        MissedWrite() { super("OCR 持久化未命中预期记录"); }
    }
    static void requireWrite(int rows) {
        if (rows != 1) throw new MissedWrite();
    }
}
