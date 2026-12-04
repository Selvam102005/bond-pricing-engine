# Performance benchmarks

The benchmark suite uses JMH and is kept under `src/jmh/java`, separate from
production code. It measures the existing `BondPricingEngine`,
`BondValuationDemandService`, and `DemandCalculator` implementations without
changing their formulas or API contracts.

The project targets Java 17 bytecode, but compiling requires JDK 21 or later
because Maven configures `proc=full` for annotation processing. A clean
annotation-processing compile, without running tests or benchmarks, is
`mvn clean test-compile -DskipTests`.

The benchmark parameters cover approximately 1-year, 10-year, and 30-year
bonds, each with annual, semiannual, and quarterly coupons. The bond setup is
performed once per JMH trial, so object creation and scenario construction are
not included in operation timings. The configured defaults use two 1-second
warm-up iterations, three 1-second measurement iterations, and two forks.

From the project root, run these PowerShell commands:

```powershell
mvn clean -DskipTests test-compile dependency:build-classpath `
  -Dmdep.includeScope=test -Dmdep.outputFile=target/jmh-classpath.txt
$jmhClasspath = "target/test-classes;target/classes;" + (Get-Content target/jmh-classpath.txt -Raw)
java -cp $jmhClasspath org.openjdk.jmh.Main `
  com.yubi.bondengine.benchmark.BondPricingBenchmark -wi 2 -i 3 -f 2 -w 1 -r 1 `
  -rf json -rff target/jmh-results.json
Copy-Item target/jmh-results.json benchmarks/results/jmh-results.json
```

The benchmark writes generated output to `target/jmh-results.json`; the
committed artifact is `benchmarks/results/jmh-results.json`, copied from the
generated output without changing the measurements. JMH reports average time
and throughput for every operation/scenario combination. The benchmark
uses ACT/365, a 5% coupon, a 5% market yield, and a face value of 1,000,000 as
fixed measurement inputs; these are benchmark fixtures, not application-wide
financial assumptions.
The checked-in result JSON does not record the source commit, so its results
cannot be attributed to a specific revision from the available artifact.
