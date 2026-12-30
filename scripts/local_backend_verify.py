#!/usr/bin/env python3
"""Native PostgreSQL 16 integration-test runner for local macOS/Linux development.

Always creates a disposable synthetic cluster; never accepts a database URL or
existing data directory. This is a developer-run entry point, not a service.
"""
from __future__ import annotations

import argparse
import errno
from contextlib import ExitStack
import os
from pathlib import Path
import re
import secrets
import shlex
import shutil
import socket
import subprocess
import sys
import tempfile

if __package__:
    from .local_cache import cache_environment, postgres_temp_parent
else:
    from local_cache import cache_environment, postgres_temp_parent

ROOT = Path(__file__).resolve().parents[1]
BACKEND = ROOT / "backend-repo"
SCOPES = {
    "all": (),
    "ci-postgres": ("-Djacoco.skip=true",),
    "database-check": (
        "-Dtest=DatabaseCheckServiceTest,ControllerAccessPolicyTest,AuthorizationInterceptorTest,BackendRestartServiceTest,BackendRestartGateTest,ReadOnlyDegradationInterceptorTest,DiagnosticEndpointPermissionsTest",
        "-Dit.test=DatabaseCheckPostgresqlIT",
    ),
    "archive-governance": (
        "-Dtest=DataQualityServiceImplTest,DataRelationServiceImplTest,ExternalArchiveAccessServiceTest,GlobalExceptionHandlerTest",
        "-Dit.test=ArchiveGovernancePostgresqlIT,FlywayFreshDatabasePostgresqlIT,DatabaseCheckPostgresqlIT,"
        "DataExchangeValidationPostgresqlIT,DataQualitySamplePostgresqlIT,ArchiveHistoryTicketPostgresqlIT,"
        "DataQualityRepairOrderPostgresqlIT,QualityCaseReviewPostgresqlIT,DataRelationOverviewPostgresqlIT",
    ),
    "database-check-load": (
        "-Dtest=DatabaseCheckServiceTest",
        "-Dit.test=DatabaseCheckCapacityExperiment",
        "-Djacoco.skip=true",
    ),
    "query-throughput": (
        "-Dtest=PatientServiceTest",
        "-Dit.test=QueryThroughputExperiment",
        "-Djacoco.skip=true",
    ),
    "native-backup": (
        "-Dtest=FlywayMigrationChecksumTest,FlywayConfigurationDefaultsTest",
        "-Dit.test=FlywayNativeBackupRehearsal",
    ),
    "registration-dates": (
        "-Dtest=StatisticsDataExchangeServiceTest,DatabaseCheckServiceTest,PatientServiceTest",
        "-Dit.test=CoreDataExchangePostgresqlIT,DataExchangeValidationPostgresqlIT,"
        "PatientAnalyticsServicePostgresqlIT,DatabaseCheckPostgresqlIT,MedicalImportAuthorizationPostgresqlIT,"
        "ScanImportCacheInvalidationPostgresqlIT",
    ),
    "scan-csv": (
        "-Dtest=ScanDataExchangeServiceTest,ControllerAccessPolicyTest,AuthorizationInterceptorTest",
        "-Dit.test=CoreDataExchangePostgresqlIT,CsvExportConnectionPostgresqlIT,DataExchangeValidationPostgresqlIT,"
        "ScanImportProtectionPostgresqlIT,ScanImportCacheInvalidationPostgresqlIT",
    ),
    "migration-history": (
        "-Dtest=MigrationServiceImplTest,MigrationSummaryCacheTest,OssControllerTest,OssMigrationManagementControllerTest,"
        "MigrationSourceResolverTest,NginxOnlyMigrationSourceResolverTest,MigrationTempFilesTest,"
        "OssMigrationRoutePolicyTest,OssServiceImplTest",
        "-Dit.test=OssMigrationManagementMapperPostgresqlIT",
    ),
    # Exercise the application startup heartbeat before both availability suites.
    "availability-order": (
        "-Dtest=DeploymentReadinessServiceTest",
        "-Dit.test=OssCredentialApplicationPostgresqlIT,AvailabilityRetentionPostgresqlIT,AvailabilityHeartbeatPostgresqlIT",
        "-Dfailsafe.runOrder=reversealphabetical",
    ),
    "lifecycle-acceptance": (
        "-Dtest=ControllerAccessPolicyTest,AuthorizationInterceptorTest,DiagnosticEndpointPermissionsTest,"
        "LogRetentionCleanerTest,LogControllerTest,DataRelationServiceImplTest,DataRelationControllerTest,DataRelationComparisonUtilsTest",
        "-Dit.test=FlywayFreshDatabasePostgresqlIT,DataRelationOverviewPostgresqlIT,DataQualityRepairOrderPostgresqlIT,"
        "RepairOrderTransactionPostgresqlIT,MedicalWriteAuthorizationPostgresqlIT,MedicalImportAuthorizationPostgresqlIT,"
        "InternalDisclosureAuditPostgresqlIT,DurableAuditPostgresqlIT,AvailabilityRetentionPostgresqlIT,"
        "AccessLogPartitionPostgresqlIT,DataExchangeValidationPostgresqlIT",
    ),
    "relation-review": (
        "-Dtest=DataRelationServiceImplTest,DataRelationControllerTest,DataRelationComparisonUtilsTest",
        "-Dit.test=DataRelationOverviewPostgresqlIT,RepairOrderTransactionPostgresqlIT,DataExchangeValidationPostgresqlIT",
    ),
    "controller-repositories": (
        "-Dtest=ArchiveExportJobDownloadTest,ArchiveExportJobOwnershipTest,ArchiveExportJobPolicyTest,"
        "ArchiveManifestServiceTest,DataRelationServiceImplTest,DataRelationControllerTest,DiagnosticEndpointPermissionsTest",
        "-Dit.test=ArchiveManifestPostgresqlIT,ArchiveExportJobStatePostgresqlIT,DataRelationOverviewPostgresqlIT,"
        "BackendMixedHttpPostgresqlIT,InternalDisclosureAuditPostgresqlIT",
    ),
    "controller-boundaries": (
        "-Dtest=PatientControllerTest,PatientServiceTest,PatientKeywordProtocolTest,PatientIdCardProtocolTest,ClassificationBoundaryTest",
        "-Dit.test=InternalDisclosureAuditPostgresqlIT,ClassificationAuditPostgresqlIT,AutomaticClassificationPostgresqlIT,"
        "OcrBatchPostgresqlIT,NumericCodeLookupPostgresqlIT",
    ),
    "archive-history": (
        "-Dtest=ArchiveRecordServiceImplTest,ScanServiceArchiveLookupTest,ScanServiceCacheTest,ArchiveExportSummaryServiceTest,ScanServiceImplTest,ArchiveImportClaimCheckTest,ArchiveIdentityCacheInvalidationTest,ArchiveImportFileConflictTest,ScanDataExchangeServiceTest",
        "-Dit.test=ArchiveGovernancePostgresqlIT,DataQualitySamplePostgresqlIT,ArchiveLookupBoundaryPostgresqlIT,ArchiveExportSummaryPostgresqlIT,LargeArchiveScanCachePostgresqlIT,"
        "RepairOrderTransactionPostgresqlIT,DataQualityRepairOrderPostgresqlIT,ArchiveLinkRefreshPostgresqlIT,"
        "DataExchangeValidationPostgresqlIT,ArchiveReadModelPostgresqlIT,CoreDataExchangePostgresqlIT,"
        "MedicalRecordImportBoundaryPostgresqlIT,StatisticsImportRollbackPostgresqlIT,"
        "MedicalImportAuthorizationPostgresqlIT,ScanImportCacheInvalidationPostgresqlIT",
    ),
    "route04-pool": (
        "-Dtest=ArchiveReadModelTest,ArchiveReadSummaryV1Test",
        "-Dit.test=ArchiveMixedSoakExperiment",
        "-Dmrr.test.route04.synthetic=true",
        "-Dmrr.test.route04.poolOnly=true",
    ),
    "route04-soak": (
        "-Dtest=ArchiveReadModelTest,ArchiveReadSummaryV1Test",
        "-Dit.test=ArchiveMixedSoakExperiment",
        "-Dmrr.test.route04.synthetic=true",
    ),
    "w3-audit-chain": (
        "-Dtest=AuditPayloadSanitizerTest,ArchiveIdentityWritePreparationTest",
        "-Dit.test=AuditAppendOnlyChainExperiment",
        "-Dmrr.test.w3.audit.synthetic=true",
    ),
    "ld-consumer-regression": (
        "-Dtest=ExternalArchiveAccessServiceTest,ExternalArchiveControllerImageTest,ExternalArchiveControllerDownloadAuditTest,ArchiveExportJobPreflightTest,ArchiveExportJobDownloadTest,ArchiveExportJobOwnershipTest,ArchiveManifestServiceTest,MigrationServiceImplTest,ArchiveIdentityCacheInvalidationTest,GenerationAwareScanCacheRecoveryTest,OssSignedUrlCacheTest",
        "-Dit.test=ExternalArchiveAccessPostgresqlIT,ArchiveExportJobStatePostgresqlIT,ArchiveExportRecoveryPostgresqlIT,ArchiveManifestPostgresqlIT,OcrExecutionPostgresqlIT,ClassificationAuditPostgresqlIT,OssMigrationManagementMapperPostgresqlIT,RepairOrderTransactionPostgresqlIT,ArchiveLinkRefreshPostgresqlIT",
    ),
    "ld-consumer-fence": (
        "-Dtest=ArchiveManifestServiceTest,MigrationServiceImplTest,ArchiveIdentityCacheInvalidationTest,GenerationAwareScanCacheRecoveryTest,OssSignedUrlCacheTest",
        "-Dit.test=ArchiveConsumerFenceExperiment,ArchiveManifestPostgresqlIT,OcrExecutionPostgresqlIT,ClassificationAuditPostgresqlIT,AutomaticClassificationPostgresqlIT,OssMigrationManagementMapperPostgresqlIT,RepairOrderTransactionPostgresqlIT,ArchiveLinkRefreshPostgresqlIT",
        "-Dmrr.test.relation.lifecycle.synthetic=true",
        "-Dmrr.test.master.lifecycle.synthetic=true",
        "-Dmrr.test.consumer.fence.synthetic=true",
    ),
    "export-ownership": (
        "-Dtest=ArchiveExportTempFileManagerTest,ArchiveExportJobFailureTest,ArchiveExportJobOwnershipTest,ArchiveExportRecoveryTest",
        "-Dit.test=ArchiveExportOwnershipExperiment,ArchiveExportJobStatePostgresqlIT,ArchiveExportRecoveryPostgresqlIT",
        "-Dmrr.test.export.ownership.synthetic=true",
    ),
    "ld-export-fence": (
        "-Dtest=ArchiveExportJobPreflightTest,ArchiveExportJobDownloadTest,ArchiveExportJobOwnershipTest,ArchiveExportJobPolicyTest",
        "-Dit.test=ArchiveExportVersionFenceExperiment,ArchiveExportJobStatePostgresqlIT,ArchiveExportRecoveryPostgresqlIT,ArchiveExportSummaryPostgresqlIT",
        "-Dmrr.test.relation.lifecycle.synthetic=true",
        "-Dmrr.test.master.lifecycle.synthetic=true",
        "-Dmrr.test.external.fence.synthetic=true",
        "-Dmrr.test.export.fence.synthetic=true",
    ),
    "ld-storage-version": (
        "-Dtest=NasArchiveImageSourceTest,NasOperationIsolationTest,OssArchiveImageSourceTest,OssObjectReaderTest",
        "-Dit.test=ArchiveExternalVersionFenceExperiment,ExternalArchiveAccessPostgresqlIT",
        "-Dmrr.test.relation.lifecycle.synthetic=true",
        "-Dmrr.test.master.lifecycle.synthetic=true",
        "-Dmrr.test.external.fence.synthetic=true",
    ),
    "ld-external-fence": (
        "-Dtest=ExternalArchiveAccessServiceTest,ExternalArchiveControllerImageTest,ExternalArchiveControllerDownloadAuditTest",
        "-Dit.test=ArchiveExternalVersionFenceExperiment,ExternalArchiveAccessPostgresqlIT",
        "-Dmrr.test.relation.lifecycle.synthetic=true",
        "-Dmrr.test.master.lifecycle.synthetic=true",
        "-Dmrr.test.external.fence.synthetic=true",
    ),
    "master-lifecycle": (
        "-Dtest=ArchiveIdentityWritePreparationTest,PatientLinkExecutionGuardTest,ArchiveReadModelTest",
        "-Dit.test=ArchiveMasterLifecycleExperiment",
        "-Dmrr.test.relation.lifecycle.synthetic=true",
        "-Dmrr.test.master.lifecycle.synthetic=true",
    ),
    "relation-lifecycle": (
        "-Dtest=ArchiveIdentityWritePreparationTest,PatientLinkExecutionGuardTest,ArchiveReadModelTest",
        "-Dit.test=ArchiveRelationLifecycleExperiment,RepairOrderTransactionPostgresqlIT,DataQualityRepairOrderPostgresqlIT,ArchiveReadModelPostgresqlIT",
        "-Dmrr.test.relation.lifecycle.synthetic=true",
    ),
    "w5-extended": (
        "-Dtest=ArchiveIdentityWritePreparationTest,PatientImportServiceTest,PatientLinkExecutionGuardTest",
        "-Dit.test=ArchiveEnforceExtendedExperiment,ArchiveEnforceRolloutExperiment,ArchiveUnifiedEditExperiment,ArchivePatientUnifiedCommandExperiment",
        "-Dmrr.test.w5.enforce.synthetic=true",
        "-Dmrr.test.w5.extended.synthetic=true",
        "-Dmrr.test.w4.edit.synthetic=true",
        "-Dmrr.test.w4.patient.synthetic=true",
    ),
    "w5-enforce": (
        "-Dtest=ArchiveIdentityWritePreparationTest,AuthorizationInterceptorTest,AuditPayloadSanitizerTest",
        "-Dit.test=ArchiveEnforceRolloutExperiment,ArchiveUnifiedEditExperiment,ArchivePatientUnifiedCommandExperiment",
        "-Dmrr.test.w5.enforce.synthetic=true",
        "-Dmrr.test.w4.edit.synthetic=true",
        "-Dmrr.test.w4.patient.synthetic=true",
    ),
    "w4-bypass": (
        "-Dtest=AuthorizationInterceptorTest,AuditPayloadSanitizerTest,MigrationServiceImplTest",
        "-Dit.test=ArchiveLegacyBypassExperiment",
        "-Dmrr.test.w4.bypass.synthetic=true",
    ),
    "w4-patient": (
        "-Dtest=PatientImportServiceTest,PatientLinkExecutionGuardTest,ArchivePatientObservationTest",
        "-Dit.test=ArchivePatientUnifiedCommandExperiment,ArchiveUnifiedEditExperiment,RepairOrderTransactionPostgresqlIT",
        "-Dmrr.test.w4.edit.synthetic=true",
        "-Dmrr.test.w4.patient.synthetic=true",
    ),
    "w4-unified-edit": (
        "-Dtest=ArchiveIdentityWritePreparationTest,ScanServiceImplTest",
        "-Dit.test=ArchiveUnifiedEditExperiment,RepairOrderTransactionPostgresqlIT",
        "-Dmrr.test.w4.edit.synthetic=true",
    ),
    "w6-compatibility": (
        "-Dtest=ArchiveRecordServiceImplTest,ArchiveRecordControllerTest,DataRelationServiceImplTest,ArchiveReadModelTest",
        "-Dit.test=ArchiveCompatibilityFreezeExperiment,ArchiveStatisticsDecouplingExperiment,ArchiveReadModelPostgresqlIT",
        "-Dmrr.test.w6.compatibility.synthetic=true",
        "-Dmrr.test.w4.statistics.synthetic=true",
    ),
    "w4-statistics": (
        "-Dtest=ArchiveIdentityWritePreparationTest,ArchiveImportClaimCheckTest,StatisticsServiceImplTest",
        "-Dit.test=ArchiveStatisticsDecouplingExperiment,LegacyWriteDifferentialExperiment",
        "-Dmrr.test.w4.statistics.synthetic=true",
        "-Dmrr.test.w1.synthetic=true",
    ),
    "w4-shadow": (
        "-Dtest=ArchiveIdentityObservationRepositoryTest,ArchiveIdentityWritePreparationTest,ArchiveImportClaimCheckTest",
        "-Dit.test=ArchiveWriteShadowExperiment",
        "-Dmrr.test.w4.shadow.synthetic=true",
    ),
    "w3-import-atomic": (
        "-Dtest=ArchiveImportClaimCheckTest,TabularImportFileReaderTest,ArchiveIdentityWritePreparationTest",
        "-Dit.test=ArchiveImportAtomicityExperiment",
        "-Dmrr.test.w3.import.atomic.synthetic=true",
    ),
    "w3-import-lock": (
        "-Dtest=ArchiveIdentityWritePreparationTest,ArchiveImportClaimCheckTest,TabularImportFileReaderTest",
        "-Dit.test=ArchiveImportLockDomainExperiment",
        "-Dmrr.test.w3.import.synthetic=true",
    ),
    "w2-command": (
        "-Dtest=ArchiveIdentityWritePreparationTest,ArchiveIdentityObservationRepositoryTest,ArchiveIdentityPeerObservationTest",
        "-Dit.test=ArchiveIdentityCommandPostgresqlExperiment,LegacyWriteDifferentialExperiment",
        "-Dmrr.test.w1.synthetic=true",
        "-Dmrr.test.w2.synthetic=true",
    ),
    "w1-legacy": (
        "-Dtest=ArchiveExportJobDownloadTest,ArchiveExportJobPreflightTest,ExternalArchiveAccessServiceTest,MigrationServiceImplTest,ArchiveIdentityCacheInvalidationTest",
        "-Dit.test=LegacyWriteDifferentialExperiment,ExternalArchiveAccessPostgresqlIT,ArchiveExportJobStatePostgresqlIT,ArchiveManifestPostgresqlIT,OcrExecutionPostgresqlIT,ClassificationAuditPostgresqlIT,AutomaticClassificationPostgresqlIT,OssMigrationManagementMapperPostgresqlIT,ScanImportCacheInvalidationPostgresqlIT,RepairOrderTransactionPostgresqlIT,CoreDataExchangePostgresqlIT",
        "-Dmrr.test.w1.synthetic=true",
    ),
    "r3-snapshot": (
        "-Dtest=ArchiveReadModelTest,ArchiveReadSummaryV1Test,EncounterReadIdentityTest,ArchiveIdentityObservationRepositoryTest",
        "-Dit.test=ArchiveIdentitySnapshotExperiment,ArchiveIdentityShadowExperiment,ArchiveReadModelPostgresqlIT",
        "-Dmrr.test.r3.snapshot.synthetic=true",
        "-Dmrr.test.shadow.synthetic=true",
    ),
    "r3-rollout": (
        "-Dtest=ArchiveReadModelTest,ArchiveReadSummaryV1Test,AuthorizationInterceptorTest",
        "-Dit.test=ArchiveReadRolloutExperiment,InternalDisclosureAuditPostgresqlIT",
        "-Dmrr.test.r3.rollout.synthetic=true",
    ),
    "g07-restart-health": (
        "-Dtest=ArchiveReadModelTest,AuthorizationInterceptorTest",
        "-Dit.test=ArchiveRestartHealthExperiment",
        "-Dmrr.test.g07.restart.synthetic=true",
    ),
    "http-toctou": (
        "-Dtest=ImageContentTomcatTest,ImageContentControllerTest,ExternalArchiveControllerImageTest,ArchiveExportJobDownloadTest,HttpByteRangeTest,ExternalArchiveAccessServiceTest",
        "-Dit.test=ArchiveCustomAuthHttpExperiment",
        "-Dmrr.test.http.custom.synthetic=true",
        "-Dmrr.test.http.range.synthetic=true",
        "-Dmrr.test.http.toctou.synthetic=true",
    ),
    "http-range-fence": (
        "-Dtest=ImageContentTomcatTest,ImageContentControllerTest,ExternalArchiveControllerImageTest,ArchiveExportJobDownloadTest,HttpByteRangeTest,ExternalArchiveAccessServiceTest",
        "-Dit.test=ArchiveCustomAuthHttpExperiment",
        "-Dmrr.test.http.custom.synthetic=true",
        "-Dmrr.test.http.range.synthetic=true",
    ),
    "http-disconnect": (
        "-Dtest=ImageContentTomcatTest,ExternalArchiveControllerDownloadAuditTest,ExternalArchiveControllerImageTest,ExternalArchiveAccessServiceTest,DocumentationAccessServiceTest,AuthorizationInterceptorTest",
        "-Dit.test=ArchiveCustomAuthHttpExperiment",
        "-Dmrr.test.http.custom.synthetic=true",
        "-Dmrr.test.http.disconnect.synthetic=true",
    ),
    "http-custom-auth": (
        "-Dtest=ExternalArchiveAccessServiceTest,DocumentationAccessServiceTest,AuthorizationInterceptorTest",
        "-Dit.test=ArchiveCustomAuthHttpExperiment",
        "-Dmrr.test.http.custom.synthetic=true",
    ),
    "stage3-preacceptance": (
        "-Dtest=ImageContentTomcatTest,ImageContentControllerTest,ExternalArchiveControllerImageTest,"
        "ArchiveExportJobDownloadTest,HttpByteRangeTest,ExternalArchiveAccessServiceTest,"
        "ExternalArchiveControllerDownloadAuditTest,DocumentationAccessServiceTest,AuthorizationInterceptorTest",
        "-Dit.test=ArchiveCustomAuthHttpExperiment",
        "-Dmrr.test.http.custom.synthetic=true",
        "-Dmrr.test.http.delivery.performance.synthetic=true",
        "-Dmrr.test.http.revoke.synthetic=true",
        "-Dmrr.test.http.disconnect.synthetic=true",
        "-Dmrr.test.http.range.synthetic=true",
    ),
    "http-revoke-window": (
        "-Dtest=ImageContentTomcatTest,ExternalArchiveControllerImageTest,ExternalArchiveAccessServiceTest",
        "-Dit.test=ArchiveCustomAuthHttpExperiment",
        "-Dmrr.test.http.custom.synthetic=true",
        "-Dmrr.test.http.revoke.synthetic=true",
    ),
    "http-entry-fence": (
        "-Dtest=AuthorizationInterceptorTest,ArchiveReadModelTest",
        "-Dit.test=ArchiveHttpEntryFenceExperiment",
        "-Dmrr.test.http.entry.fence.synthetic=true",
    ),
    "g07-http-soak": (
        "-Dtest=ArchiveReadModelTest,ArchiveReadSummaryV1Test,AuthorizationInterceptorTest",
        "-Dit.test=ArchiveSkewHttpSoakExperiment",
        "-Dmrr.test.g07.http.soak.synthetic=true",
    ),
    "r3-scale-stage3": (
        "-Dtest=ArchiveReadModelTest,ArchiveReadSummaryV1Test",
        "-Dit.test=ArchiveReadScaleExperiment",
        "-Dmrr.test.r3.scale.synthetic=true",
        "-Dmrr.test.r3.scale.stage3=true",
    ),
    "r3-scale-stage2": (
        "-Dtest=ArchiveReadModelTest,ArchiveReadSummaryV1Test",
        "-Dit.test=ArchiveReadScaleExperiment",
        "-Dmrr.test.r3.scale.synthetic=true",
        "-Dmrr.test.r3.scale.stage2=true",
    ),
    "r3-scale": (
        "-Dtest=ArchiveReadModelTest,ArchiveReadSummaryV1Test",
        "-Dit.test=ArchiveReadScaleExperiment",
        "-Dmrr.test.r3.scale.synthetic=true",
    ),
    "g04-alert-capacity": (
        "-Dtest=ArchiveReadModelTest,AuthorizationInterceptorTest",
        "-Dit.test=MedicalAuditAlertLeaseExperiment,MedicalAuditAlertDeliveryExperiment,MedicalAuditGapExperiment",
        "-Dmrr.test.r3.gap.synthetic=true",
        "-Dmrr.test.g04.delivery.synthetic=true",
        "-Dmrr.test.g04.lease.synthetic=true",
    ),
    "g04-alert-delivery": (
        "-Dtest=ArchiveReadModelTest,AuthorizationInterceptorTest",
        "-Dit.test=MedicalAuditAlertDeliveryExperiment,MedicalAuditGapExperiment",
        "-Dmrr.test.r3.gap.synthetic=true",
        "-Dmrr.test.g04.delivery.synthetic=true",
    ),
    "r3-gap": (
        "-Dtest=ArchiveReadModelTest,AuthorizationInterceptorTest",
        "-Dit.test=MedicalAuditGapExperiment,InternalDisclosureAuditPostgresqlIT,FlywayFreshDatabasePostgresqlIT",
        "-Dmrr.test.r3.gap.synthetic=true",
    ),
    "r3-relations": (
        "-Dtest=ArchiveReadModelTest,ArchiveReadSummaryV1Test,ArchiveReadAssemblyServiceTest,ArchiveReadObservationRepositoryTest",
        "-Dit.test=ArchiveReadModelPostgresqlIT,DataRelationOverviewPostgresqlIT,RepairOrderTransactionPostgresqlIT",
    ),
    "r3-http": (
        "-Dtest=ArchiveReadSummaryV1Test,AuthorizationInterceptorTest",
        "-Dit.test=ArchiveReadHttpExperiment",
        "-Dmrr.test.r3.http.synthetic=true",
    ),
    "r3-shadow": (
        "-Dtest=ArchiveReadModelTest,ArchiveReadSummaryV1Test",
        "-Dit.test=ArchiveIdentityShadowExperiment",
        "-Dmrr.test.shadow.synthetic=true",
    ),
    "history-by-shelf": (
        "-Dtest=ExternalArchiveAccessServiceTest,ExternalArchiveControllerImageTest,ImageContentServiceImplTest,"
        "ExternalArchiveIntegrationStatusControllerTest,"
        "ExternalArchiveControllerDownloadAuditTest,SearchServiceImplTest,SearchControllerTest,AuthorizationInterceptorTest,"
        "ControllerAccessPolicyTest,ArchivePatientObservationTest",
        "-Dit.test=ExactPatientDisclosurePostgresqlIT,ExternalArchiveAccessPostgresqlIT,InternalDisclosureAuditPostgresqlIT,"
        "ArchiveHistoryTicketPostgresqlIT",
    ),
    "exact-patient": (
        "-Dtest=ArchivePatientObservationTest,SearchServiceImplTest,SearchControllerTest,EncounterReadIdentityTest,AuthorizationInterceptorTest",
        "-Dit.test=ExactPatientDisclosurePostgresqlIT,ArchiveReadModelPostgresqlIT",
        "-Dspring.flyway.target=20261210130000",
        "-Dmrr.test.exact-patient.published-only=true",
    ),
    "patient-link": (
        "-Dtest=PatientLinkExecutionGuardTest,DiagnosticEndpointPermissionsTest,PatientServiceTest,PatientImportServiceTest",
        "-Dit.test=DataQualityRepairOrderPostgresqlIT,RepairOrderTransactionPostgresqlIT,"
        "FlywayFreshDatabasePostgresqlIT,InternalDisclosureAuditPostgresqlIT,"
        "DataExchangeValidationPostgresqlIT,DataRelationOverviewPostgresqlIT",
    ),
}
PG_TOOLS = ("postgres", "initdb", "pg_ctl", "createdb", "psql")
MIN_FREE_BYTES = 2 * 1024**3


def clean_environment(java_home: Path) -> dict[str, str]:
    # Do not inherit application, PostgreSQL, Java injection or production DSN variables.
    allowed = ("HOME", "USER", "LOGNAME", "PATH", "TMPDIR", "LANG", "LC_ALL", "TERM",
               "HTTP_PROXY", "HTTPS_PROXY", "NO_PROXY", "http_proxy", "https_proxy", "no_proxy")
    env = {key: os.environ[key] for key in allowed if key in os.environ}
    env.update(cache_environment())
    env.update(JAVA_HOME=str(java_home), PATH=str(java_home / "bin") + os.pathsep + env.get("PATH", ""),
               LC_ALL="C", JWT_SECRET_KEY=secrets.token_urlsafe(48),
               MRR_TEST_PYTHON=sys.executable)
    return env


def resolve_tools(pg_bin: Path | None, java_home: Path | None) -> tuple[Path, Path]:
    pg = pg_bin or next((p for p in (
        Path("/opt/homebrew/opt/postgresql@16/bin"),
        Path("/usr/local/opt/postgresql@16/bin"),
        Path("/usr/lib/postgresql/16/bin"),
    ) if (p / "postgres").is_file()), None)
    if pg is None:
        executable = shutil.which("postgres")
        pg = Path(executable).parent if executable else None
    java = java_home or next((p for p in (
        Path("/opt/homebrew/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"),
        Path("/usr/local/opt/openjdk@21/libexec/openjdk.jdk/Contents/Home"),
    ) if (p / "bin/java").is_file()), None)
    if java is None and os.environ.get("JAVA_HOME"):
        java = Path(os.environ["JAVA_HOME"])
    if pg is None or java is None:
        raise ValueError("PostgreSQL 16 and Java 21 are required; specify --pg-bin and --java-home")
    pg, java = pg.resolve(strict=True), java.resolve(strict=True)
    if not all(os.access(pg / tool, os.X_OK) and (pg / tool).is_file() for tool in PG_TOOLS):
        raise ValueError("PostgreSQL native tools are incomplete")
    if not (java / "bin/java").is_file() or not os.access(java / "bin/java", os.X_OK):
        raise ValueError("Java executable is missing")
    return pg, java


def version_check(pg: Path, java: Path, env: dict[str, str]) -> None:
    for executable, flag, pattern, name in (
        (pg / "postgres", "--version", r"PostgreSQL\) 16\.", "PostgreSQL 16"),
        (java / "bin/java", "-version", r'version "21(?:\.|")', "Java 21"),
    ):
        result = subprocess.run([str(executable), flag], env=env, capture_output=True,
                                text=True, timeout=15, check=True)
        if not re.search(pattern, result.stdout + result.stderr):
            raise ValueError(f"{name} required")
        print(f"PASS {name}", flush=True)


def maven_command(scope: str) -> list[str]:
    # No arbitrary Maven arguments, profiles, skip flags or URL overrides.
    # Resolve with the project's configured repositories, not feeds injected by dependency POMs.
    goals = ("test-compile", "failsafe:integration-test", "failsafe:verify") if scope == "ci-postgres" else ("verify",)
    return [str(BACKEND / "mvnw"), "-B", "-ntp", "--ignore-transitive-repositories",
            "-Dlocal.config.exclude=true", *SCOPES[scope], "clean", *goals]


def expected_integrations(scope: str) -> set[str]:
    if scope in ("all", "ci-postgres"):
        source = BACKEND / "src/test/java"
        return {path.stem for path in source.rglob("*IT.java")}
    return set(SCOPES[scope][1].removeprefix("-Dit.test=").split(","))


def local_port() -> int:
    with socket.socket() as probe:
        probe.bind(("127.0.0.1", 0))
        return probe.getsockname()[1]


def fork_ports(count: int = 2) -> tuple[int, ...]:
    """Reserve every candidate port together while checking a loopback prefix."""
    if count not in (2, 3, 4):
        raise ValueError("Expected two to four isolated forks")
    for _ in range(32):
        prefix = local_port() // 10
        ports = tuple(prefix * 10 + n for n in range(1, count + 1))
        try:
            with ExitStack() as bindings:
                for port in ports:
                    bindings.enter_context(socket.socket()).bind(("127.0.0.1", port))
                return ports
        except OSError as exc:
            if exc.errno != errno.EADDRINUSE:
                raise
    raise RuntimeError("No free PostgreSQL port group for isolated forks")


def _remove_stopped_data(data: Path) -> None:
    try:
        shutil.rmtree(data)
    except OSError as failure:
        # Finder can recreate .DS_Store between the final unlink and rmdir.
        # Retry only this final directory removal, never recurse into unexpected leftovers.
        metadata = data / ".DS_Store"
        if (failure.errno != errno.ENOTEMPTY or data.is_symlink() or
                list(data.iterdir()) != [metadata] or metadata.is_symlink() or not metadata.is_file()):
            raise
        metadata.unlink()
        data.rmdir()


def run_lab(pg: Path, env: dict[str, str], scope: str, *, parallel: bool = False, forks: int = 2) -> int:
    if parallel and scope not in ("all", "ci-postgres"):
        raise ValueError("--parallel requires --scope all or ci-postgres")
    if scope == "ci-postgres" and not parallel:
        raise ValueError("ci-postgres is only the isolated database shard and requires --parallel")
    if forks not in (2, 3, 4) or (not parallel and forks != 2):
        raise ValueError("Extra forks require --parallel and two to four isolated services")
    ports = fork_ports(forks) if parallel else None
    # A short, private path also avoids macOS UNIX socket path length limits.
    parent = postgres_temp_parent()
    if shutil.disk_usage(parent).free < MIN_FREE_BYTES:
        raise ValueError("Insufficient disk space for the isolated test cluster")
    lab = Path(tempfile.mkdtemp(prefix="mrr-it-", dir=parent))
    lab.chmod(0o700)
    print(f"Isolated synthetic test lab: {lab}", flush=True)
    data, sock = lab / "data", lab / "socket"
    sock.mkdir(mode=0o700)
    password = secrets.token_urlsafe(32)
    pwfile = lab / "init-password"
    with os.fdopen(os.open(pwfile, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600), "w") as handle:
        handle.write(password + "\n")
    servers = ExitStack()
    result = 1

    def command(args, *, timeout=60, extra_env=None, log=None):
        completed = subprocess.run([str(arg) for arg in args], env=extra_env or env,
                                   cwd=BACKEND, text=True, capture_output=True, timeout=timeout)
        if log:
            (lab / log).write_text((completed.stdout + completed.stderr).replace(password, "[REDACTED]"),
                                   encoding="utf-8")
        if completed.returncode:
            raise RuntimeError(f"{Path(args[0]).name} failed ({completed.returncode}); see private lab logs")
        return completed.stdout.strip()

    def start_instance(data, prefix, port=None):
        started = False

        def stop():
            # Also check a partially started instance. Only ever stop this newly created directory.
            status = subprocess.run([str(pg / "pg_ctl"), "-D", str(data), "status"],
                                    env=env, capture_output=True, timeout=15)
            if started or status.returncode == 0:
                command([pg / "pg_ctl", "-D", data, "-w", "-t", "30", "stop", "-m", "fast"],
                        log=prefix + "stop.log")
            elif status.returncode != 3:
                raise RuntimeError(f"Unknown test server state; inspect {lab}")

        command([pg / "initdb", "-D", data, "-U", "imgapi", "--auth=scram-sha-256",
                 "--pwfile", pwfile, "--no-locale", "-E", "UTF8"], log=prefix + "init.log")
        if scope == "database-check-load":
            # Duration records for this invocation's synthetic statements only.
            with (data / "postgresql.conf").open("a", encoding="utf-8") as config:
                config.write("\nlog_line_prefix = 'T12|%d|'\nlog_min_duration_statement = 100\n"
                             "log_parameter_max_length = 0\nlog_timezone = 'UTC'\n")
        if scope == "w4-bypass":
            # Private synthetic log only. Do not log rejected SQL statements or bind values.
            with (data / "postgresql.conf").open("a", encoding="utf-8") as config:
                config.write("\nlog_line_prefix = 'MRR_BYPASS|%p|%u|%c|%e| '\n"
                             "log_min_error_statement = panic\nlog_error_verbosity = terse\n"
                             "log_statement = 'none'\nlog_min_messages = error\n")
        port = port or local_port()
        servers.callback(stop)
        command([pg / "pg_ctl", "-D", data, "-l", lab / (prefix + "postgres.log"), "-w", "-t", "30",
                 "-o", f"-h 127.0.0.1 -p {port} -k {shlex.quote(str(sock))}", "start"],
                log=prefix + "start.log")
        started = True
        pg_env = dict(env, PGPASSWORD=password)
        connection = ["-h", str(sock), "-p", str(port), "-U", "imgapi"]
        actual = command([pg / "psql", *connection, "-d", "postgres", "-XAt", "-v",
                          "ON_ERROR_STOP=1", "-c", "SHOW data_directory"], extra_env=pg_env)
        if Path(actual).resolve() != data.resolve():
            raise RuntimeError("Isolated cluster identity mismatch; refusing test execution")
        command([pg / "createdb", *connection, "imgapi"], extra_env=pg_env, log=prefix + "createdb.log")
        return f"jdbc:postgresql://127.0.0.1:{port}/imgapi"

    second = lab / "data2"
    siblings = []
    try:
        mvn = maven_command(scope)
        test_env = dict(env, MRR_TEST_POSTGRES_URL=start_instance(data, "", ports[0] if ports else None),
                        MRR_TEST_POSTGRES_DATA=str(data.resolve()),
                        MRR_TEST_POSTGRES_USERNAME="imgapi", MRR_TEST_POSTGRES_PASSWORD=password)
        if ports:
            # Keep data2 dedicated to the independent cross-cluster identity test.
            for number, port in enumerate(ports[1:], 2):
                sibling = lab / f"fork{number}"
                siblings.append(sibling)
                start_instance(sibling, f"fork{number}-", port)
            options = ["-Pci-isolated-it", f"-Dmrr.ci.portPrefix={ports[0] // 10}"]
            if forks != 2:
                options.append(f"-Dmrr.ci.forks={forks}")
            start = mvn.index("clean")
            mvn[start:start] = options
            test_env["MAVEN_OPTS"] = (test_env.get("MAVEN_OPTS", "") + " -XX:TieredStopAtLevel=1").strip()
            # No single data directory represents all forks. Never authorize a restart here.
            del test_env["MRR_TEST_POSTGRES_DATA"]
        if scope == "database-check-load":
            test_env["MRR_CHECK_LOAD_LAB"] = "synthetic"
        if scope == "query-throughput":
            test_env["MRR_QUERY_THROUGHPUT_LAB"] = "synthetic"
        if scope == "native-backup":
            test_env["MRR_TEST_PG_BIN"] = str(pg)
        # Checkpoint identity must distinguish same-named databases on distinct clusters.
        if "CodeKeyIndexPostgresqlIT" in expected_integrations(scope):
            test_env["MRR_TEST_POSTGRES_SECOND_URL"] = start_instance(second, "second-")
        pwfile.unlink()
        if scope == "ld-consumer-fence":
            test_env["MRR_LD_BACKUP_BIN"] = str(pg.resolve())
        if scope == "w5-extended":
            # Restart capability is restricted to this freshly initialized lab.
            test_env.update(MRR_W5_RESTART_DATA=str(data.resolve()),
                            MRR_W5_RESTART_PG_CTL=str((pg / "pg_ctl").resolve()))
        print(f"Running Maven scope {scope}; logs: {lab / 'maven.log'}", flush=True)
        with (lab / "maven.log").open("w", encoding="utf-8") as log:
            result = subprocess.run(mvn, cwd=BACKEND, env=test_env,
                                    stdout=log, stderr=subprocess.STDOUT).returncode
        if result == 0 and scope == "route04-soak":
            # Same private cluster, actual server restart plus fresh Maven/JVM/pool.
            command([pg / "pg_ctl", "-D", data, "-w", "-t", "30", "restart", "-m", "fast",
                     "-l", lab / "postgres.log"], log="restart.log")
            with (lab / "restart-maven.log").open("w", encoding="utf-8") as log:
                result = subprocess.run([*maven_command(scope)[:-2], "-Dmrr.test.route04.restart=true",
                                         "failsafe:integration-test", "failsafe:verify"], cwd=BACKEND,
                                        env=test_env, stdout=log, stderr=subprocess.STDOUT).returncode
        if result == 0 and scope == "g07-restart-health":
            # Independent first-page observations; restart PG and start a fresh JVM for each path.
            for mode in ("legacy", "shadow"):
                command([pg / "pg_ctl", "-D", data, "-w", "-t", "30", "restart", "-m", "fast",
                         "-l", lab / "postgres.log"], log=f"restart-{mode}.log")
                with (lab / f"restart-{mode}-maven.log").open("w", encoding="utf-8") as log:
                    result = subprocess.run([*maven_command(scope)[:-2], f"-Dmrr.test.g07.restart.mode={mode}",
                                             "failsafe:integration-test", "failsafe:verify"], cwd=BACKEND,
                                            env=test_env, stdout=log, stderr=subprocess.STDOUT).returncode
                if result != 0:
                    break
        if result == 0:
            # clean verify prevents stale reports from masking unexecuted tests.
            if __package__:
                from .check_test_execution import validate
            else:
                from check_test_execution import validate
            problems = validate(BACKEND / "target/failsafe-reports", expected_integrations(scope),
                                local_fork_ports=ports)
            if scope == "all":
                if __package__:
                    from .check_unit_execution import validate_units
                else:
                    from check_unit_execution import validate_units
                problems.extend(validate_units(BACKEND / "target/surefire-reports", BACKEND / "src/test/java"))
            if problems:
                result = 1
                print("\n".join(problems), file=sys.stderr)
    finally:
        pwfile.unlink(missing_ok=True)
        servers.close()
        # Retain failed labs for diagnosis; delete only our new data directory on success.
        if result == 0:
            _remove_stopped_data(data)
            for sibling in siblings:
                _remove_stopped_data(sibling)
            if second.exists():
                _remove_stopped_data(second)
            print("PASS Maven verify; isolated cluster stopped; logs retained", flush=True)
        else:
            print(f"FAIL or interrupted; private synthetic lab retained: {lab}", flush=True)
    return result


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--scope", choices=SCOPES, default="all")
    parser.add_argument("--parallel", action="store_true", help="Use independent forks for all or ci-postgres")
    parser.add_argument("--forks", type=int, default=2, choices=(2, 3, 4), help="Number of isolated test clusters")
    parser.add_argument("--pg-bin", type=Path)
    parser.add_argument("--java-home", type=Path)
    parser.add_argument("--check", action="store_true", help="Check prerequisites only; no database startup")
    args = parser.parse_args()
    try:
        if os.name != "posix":
            raise ValueError("Native runner supports macOS/Linux; use existing CI or Testcontainers on Windows")
        pg, java = resolve_tools(args.pg_bin, args.java_home)
        env = clean_environment(java)
        version_check(pg, java, env)
        if not os.access(BACKEND / "mvnw", os.X_OK):
            raise ValueError("Maven Wrapper is not executable")
        if args.check:
            print("PASS native tool prerequisites; no database started or contacted")
            print("Maven scope:", args.scope)
            return 0
        return run_lab(pg, env, args.scope, parallel=args.parallel, forks=args.forks)
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as exc:
        print(f"FAIL: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
