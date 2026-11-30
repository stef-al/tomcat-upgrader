#!/bin/bash
# Usage: probe_flags.sh <outfile>  -- probes JVM options against installed JDKs
out=$1; : > "$out"
flags=(
"-XX:PermSize=128m" "-XX:MaxPermSize=256m" "-XX:+UseConcMarkSweepGC" "-XX:+UseParNewGC" "-XX:+CMSClassUnloadingEnabled"
"-XX:CMSInitiatingOccupancyFraction=70" "-XX:+UseCMSInitiatingOccupancyOnly" "-XX:+CMSParallelRemarkEnabled" "-XX:+CMSScavengeBeforeRemark"
"-XX:+PrintGCDetails" "-XX:+PrintGCDateStamps" "-XX:+PrintGCTimeStamps" "-XX:+PrintGC" "-Xloggc:/tmp/gc.log" "-XX:+UseGCLogFileRotation"
"-XX:NumberOfGCLogFiles=5" "-XX:GCLogFileSize=10M" "-XX:+PrintTenuringDistribution" "-XX:+PrintHeapAtGC" "-XX:+PrintGCApplicationStoppedTime"
"-XX:+PrintAdaptiveSizePolicy" "-XX:+PrintReferenceGC" "-XX:+PrintGCCause" "-XX:+AggressiveOpts" "-XX:+UseBiasedLocking" "-XX:-UseBiasedLocking"
"-XX:+UseFastAccessorMethods" "-XX:+UseCompressedOops" "-XX:+UseStringDeduplication" "-XX:+UnlockCommercialFeatures" "-XX:+FlightRecorder"
"-Djava.endorsed.dirs=/tmp" "-Djava.ext.dirs=/tmp" "-Xbootclasspath/p:/tmp" "-Xincgc" "--illegal-access=permit" "--illegal-access=deny"
"-XX:+UseParallelOldGC" "-XX:+UseG1GC" "-XX:+UseZGC" "-XX:+ZGenerational" "-XX:-ZGenerational" "-XX:+UseShenandoahGC" "-XX:MaxRAMFraction=2" "-XX:MaxRAMPercentage=75"
"-XX:+UnlockExperimentalVMOptions -XX:+UseCGroupMemoryLimitForHeap" "-XX:+UseContainerSupport" "-Xverify:none" "-noverify" "-XX:+UseSplitVerifier"
"-XX:+UseMembar" "-XX:+UseLargePagesInMetaspace" "-XX:+UseCodeCacheFlushing" "-XX:+UseAppCDS" "-XX:SharedArchiveFile=/tmp/x.jsa" "-XX:+PrintFlagsFinal"
"-XX:+UseCountedLoopSafepoints" "-XX:+UseOptoBiasInlining" "-XX:+UseRTMLocking" "-Djava.security.manager" "-XX:+UseCompressedClassPointers"
"-XX:MaxMetaspaceSize=256m" "-XX:+HeapDumpOnOutOfMemoryError" "-XX:+ExitOnOutOfMemoryError" "-Xlog:gc*:file=/tmp/gc.log" "-XX:+AlwaysPreTouch"
"-XX:+UseCondCardMark" "-XX:+UseStringCache" "-XX:+OptimizeStringConcat" "-XX:+UseLWPSynchronization" "-XX:+UseVMInterruptibleIO"
"-XX:+UseLinuxPosixThreadCPUClocks" "-XX:+UseSHA" "-XX:+AllowRedefinitionToAddDeleteMethods" "-XX:+UseCompressedStrings" "-XX:+UseTLAB"
"-XX:+ScavengeBeforeFullGC" "-XX:+UseAdaptiveGCBoundary" "-XX:+UseParallelGC" "-XX:+UseSerialGC" "-XX:+UseEpsilonGC"
"-XX:+UseCompactObjectHeaders" "-XX:+EnableDynamicAgentLoading" "-XX:G1ConcRefinementThreads=4" "-XX:+UseNUMA" "-XX:InitialRAMFraction=4" "-XX:MinRAMFraction=2"
"-XX:+UseLargePages" "-XX:+UseTransparentHugePages" "-XX:+PrintVMOptions" "-Dsun.reflect.inflationThreshold=0" "-XX:+TraceClassLoading" "-XX:+TraceClassUnloading"
"-XX:+PrintCompilation" "-XX:+UseCompiler" "-XX:+UseCMSCompactAtFullCollection" "-XX:CMSFullGCsBeforeCompaction=0" "-XX:+UseAdaptiveSizePolicy"
"-XX:+UseParallelOldGC" "-XX:+UseFPUForSpilling" "-XX:+UseCRC32Intrinsics" "-XX:+CrashOnOutOfMemoryError" "-XX:OnOutOfMemoryError=kill"
"-XX:+DisableAttachMechanism" "-Dnashorn.args=--no-deprecation-warning" "-XX:+UseJVMCICompiler" "-XX:+EnableJVMCI" "-XX:ThreadPriorityPolicy=42"
"-XX:+UseThreadPriorities" "-XX:+UseSSE42Intrinsics" "-XX:+UseOnStackReplacement" "-XX:+ResizeTLAB" "-XX:+PrintSafepointStatistics"
"-XX:+UseGCOverheadLimit" "-XX:-UseGCOverheadLimit" "-XX:+UnlockDiagnosticVMOptions -XX:+LogVMOutput" "-XX:+DisableExplicitGC" "-XX:+ExplicitGCInvokesConcurrent"
)
for jdk in 8 11 17 21 25; do
  J=/usr/lib/jvm/java-$jdk-openjdk-amd64/bin/java
  for f in "${flags[@]}"; do
    res=$(cd /tmp && env -u _JAVA_OPTIONS -u JAVA_TOOL_OPTIONS -u JDK_JAVA_OPTIONS $J $f -version 2>&1); rc=$?
    msg=$(echo "$res" | grep -iE "warning|error|unrecognized|ignoring|not supported|obsolete|deprecat|removed|could not" | grep -v "^openjdk version" | head -2 | tr '\n' ' ' | cut -c1-220)
    printf "%s\t%s\t%s\t%s\n" "$jdk" "$f" "$rc" "$msg" >> "$out"
  done
done
