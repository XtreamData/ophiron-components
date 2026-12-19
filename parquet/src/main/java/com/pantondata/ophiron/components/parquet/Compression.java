package com.pantondata.ophiron.components.parquet;

import org.apache.parquet.hadoop.metadata.CompressionCodecName;

/** How Parquet Output compresses its file. */
public enum Compression {
    SNAPPY(CompressionCodecName.SNAPPY),
    GZIP(CompressionCodecName.GZIP),
    ZSTD(CompressionCodecName.ZSTD),
    NONE(CompressionCodecName.UNCOMPRESSED);

    final CompressionCodecName codec;

    Compression(CompressionCodecName codec) {
        this.codec = codec;
    }
}
