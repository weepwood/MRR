package com.weepwood.imgapi.service.impl;

import com.weepwood.imgapi.entity.MigrationJob;
import lombok.Getter;

/** Coordinator owns the aggregate; each image worker owns its own delta; checkpoints share the job transaction. */
@Getter
public final class MigrationStageMetrics {
    long observedAttempts;
    long sourceReadNanos;
    long sourceBytes;
    long objectCheckNanos;
    long putNanos;
    long putRequestedBytes;
    long putConfirmedBytes;
    long reusedBytes;
    long databaseNanos;
    long rateWaitNanos;

    MigrationStageMetrics(MigrationJob job) {
        observedAttempts=value(job.getObservedAttempts());
        sourceReadNanos=value(job.getSourceReadNanos());
        sourceBytes=value(job.getSourceBytes());
        objectCheckNanos=value(job.getObjectCheckNanos());
        putNanos=value(job.getPutNanos());
        putRequestedBytes=value(job.getPutRequestedBytes());
        putConfirmedBytes=value(job.getPutConfirmedBytes());
        reusedBytes=value(job.getReusedBytes());
        databaseNanos=value(job.getDatabaseNanos());
        rateWaitNanos=value(job.getRateWaitNanos());
    }
    MigrationStageMetrics() {}
    void merge(MigrationStageMetrics other){
        observedAttempts+=other.observedAttempts;
        sourceReadNanos+=other.sourceReadNanos;
        sourceBytes+=other.sourceBytes;
        objectCheckNanos+=other.objectCheckNanos;
        putNanos+=other.putNanos;
        putRequestedBytes+=other.putRequestedBytes;
        putConfirmedBytes+=other.putConfirmedBytes;
        reusedBytes+=other.reusedBytes;
        databaseNanos+=other.databaseNanos;
        rateWaitNanos+=other.rateWaitNanos;
    }
    private static long value(Long value){return value==null?0:value;}
    static long elapsed(long started){return Math.max(0,System.nanoTime()-started);}
}
