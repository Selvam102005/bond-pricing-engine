# High-Precision Bond Pricing Engine

## Overview

This Spring Boot application prices fixed-rate bonds from contractual terms,
settlement date, day-count convention, and yield. It generates future cash
flows, discounts them with high-precision `BigDecimal` arithmetic, separates
dirty and clean prices, calculates accrued interest, solves for yield to
maturity (YTM), and estimates demand from a supplied price-elasticity model.

The engine is deterministic and intended for repeatable valuation calculations,
API integration, testing, and benchmarking. It does not connect to live market
data.

## Supported financial functionality

`BondModels.BondInput` represents a fixed-rate, non-amortizing bond. Supported
coupon frequencies are `ANNUAL`, `SEMI_ANNUAL`, and `QUARTERLY`. Supported
day-count conventions are:

- `ACT_365`: actual days divided by 365.
- `ACT_ACT`: actual days split across calendar years, using 365 or 366 for
  each year.
- `THIRTY_360`: US 30/360 (NASD) month-end rules.

`BondPricingEngine` generates scheduled coupon cash flows, handles an irregular
final coupon period, preserves end-of-month schedules, and includes principal
in the maturity cash flow. It calculates dirty price, clean price, and accrued
interest. Its YTM solver uses safeguarded Newton-Raphson iterations with a
bisection fallback.

`DemandCalculator` uses the constant-elasticity model:

```text
Q = Q0 × (P / P0)^(-e)
```

`Q0` is reference demand, `P0` is reference price, `P` is current price, and
`e` is price elasticity. This is a parametric estimate based on supplied
assumptions, not investor order-book data or a live market-demand prediction.

## Architecture

- `controller.BondPricingController` exposes the REST endpoints and maps
  invalid request exceptions to HTTP 400 responses.
- `engine.BondPricingEngine` owns cash-flow generation, discounting, accrued
  interest, clean/dirty price calculations, and YTM solving.
- `convention.DayCountStrategy` selects the implemented day-count strategy.
- `demand.DemandCalculator`, `DemandInput`, and `DemandOutput` implement and
  represent the demand model.
- `workflow.BondValuationDemandService`, `ValuationDemandInput`, and
  `ValuationDemandOutput` coordinate valuation and demand. The combined
  workflow deliberately uses calculated clean price as current demand price;
  this is a modelling assumption, not a universal market rule.
- `model.BondModels` contains records for bond inputs, cash flows, payment
  frequencies, conventions, and pricing output.
- Validation is performed by record constructors and service methods. The
  controller returns an `{ "error": "..." }` body for handled bad requests.
- Unit tests cover engine, convention, solver, demand, and edge cases.
  `BondPricingControllerIntegrationTest` covers the HTTP layer.

## REST API

All requests use `Content-Type: application/json` and are rooted at
`/api/v1/bonds`. The examples use this bond:

```json
{
  "faceValue": 100,
  "couponRate": 0.05,
  "issueDate": "2023-01-01",
  "maturityDate": "2024-01-01",
  "settlementDate": "2023-04-01",
  "frequency": "ANNUAL",
  "dayCountConvention": "ACT_365"
}
```

### `POST /api/v1/bonds/price?yield=0.05`

Prices the request bond and returns a JSON number containing dirty price.

```powershell
# Save the bond JSON above as bond.json first.
curl.exe -X POST "http://localhost:8080/api/v1/bonds/price?yield=0.05" `
  -H "Content-Type: application/json" --data-binary "@bond.json"
```

Example response for the integration-test bond: `101.210311`. `yield` must be
finite and greater than `-1`.

### `POST /api/v1/bonds/ytm?targetPrice=101.210311`

Solves for the YTM that reproduces the supplied dirty price.

```powershell
# Reuse bond.json from the previous example.
curl.exe -X POST "http://localhost:8080/api/v1/bonds/ytm?targetPrice=101.210311" `
  -H "Content-Type: application/json" --data-binary "@bond.json"
```

Example response: `0.05` (approximately). `targetPrice` must be finite and
greater than zero; unsolvable targets return HTTP 400.

### `POST /api/v1/bonds/valuation?marketYield=0.05`

Returns dirty price, clean price, accrued interest, and the market yield.

Example response:

```json
{"dirtyPrice":101.210311,"cleanPrice":99.977434,"accruedInterest":1.232877,"marketYield":0.05}
```

### `POST /api/v1/bonds/demand`

Accepts `referenceDemand`, `referencePrice`, `currentPrice`, and `elasticity`.

```json
{"referenceDemand":100,"referencePrice":100,"currentPrice":120,"elasticity":1}
```

Response:

```json
{"referenceDemand":100,"referencePrice":100,"currentPrice":120,"elasticity":1,"estimatedDemand":83.333333333333}
```

All demand quantities and prices must be positive; elasticity must be
non-negative.

### `POST /api/v1/bonds/valuation-demand`

Accepts a `bond`, `marketYield`, `referenceDemand`, `referencePrice`, and
`elasticity`. It returns valuation fields plus demand fields, including
`currentPriceUsedForDemand`.

```json
{"bond":{"faceValue":100,"couponRate":0.05,"issueDate":"2023-01-01","maturityDate":"2024-01-01","settlementDate":"2023-04-01","frequency":"ANNUAL","dayCountConvention":"ACT_365"},"marketYield":0.05,"referenceDemand":100,"referencePrice":100,"elasticity":1}
```

The integration-test response is:

```json
{"dirtyPrice":101.210311,"cleanPrice":99.977434,"accruedInterest":1.232877,"marketYield":0.05,"referenceDemand":100,"referencePrice":100,"currentPriceUsedForDemand":99.977434,"elasticity":1,"estimatedDemand":100.022571093393}
```

Malformed JSON, missing query parameters, null fields, invalid dates, invalid
financial values, and invalid enum values produce HTTP 400 with an `error`
field.

## Build and run

The Maven project target is Java 17 (`java.version` in `pom.xml`). Use a JDK
17 installation for the supported build target. The inspected benchmark was
run separately with OpenJDK/Temurin 25.0.2; that runtime is benchmark metadata,
not the project target.

```powershell
# From the project root
cmd /c "mvn -Dmaven.repo.local=%CD%\.m2-repository test"
cmd /c "mvn -Dmaven.repo.local=%CD%\.m2-repository spring-boot:run"
```

The application listens on `http://localhost:8080`. Postman can send the same
JSON requests, or the examples above can be run with PowerShell `curl.exe`.

`mvnw.cmd` and its Maven 3.10.2 configuration are included, but the wrapper
script did not launch in the inspected PowerShell environment. The installed
Maven 3.10.2 command above was verified successfully.

### Docker

The Docker image runs the application with Java 17 and exposes port 8080.
From the project root, build the image and start a test container:

```powershell
docker build -t yubi-bond-pricing-engine:1.0 .
docker run -d --name bond-pricing-engine -p 8080:8080 yubi-bond-pricing-engine:1.0
```

Check the container status and application logs:

```powershell
docker ps
docker logs bond-pricing-engine
```

Submit the sample pricing request:

```powershell
curl.exe -X POST "http://localhost:8080/api/v1/bonds/price?yield=0.06" -H "Content-Type: application/json" --data-binary "@tests/sample_request.json"
```

When finished, stop and remove the test container:

```powershell
docker stop bond-pricing-engine
docker rm bond-pricing-engine
```

### JMH benchmarks

The benchmark source is under `src/jmh/java`. Run from the project root:

```powershell
cmd /c "mvn -Dmaven.repo.local=%CD%\.m2-repository -DskipTests test-compile dependency:build-classpath -Dmdep.includeScope=test -Dmdep.outputFile=target/jmh-classpath.txt"
$jmhClasspath = "target/test-classes;target/classes;" + (Get-Content target/jmh-classpath.txt -Raw)
java -cp $jmhClasspath org.openjdk.jmh.Main `
  com.yubi.bondengine.benchmark.BondPricingBenchmark -wi 2 -i 3 -f 2 -w 1 -r 1 `
  -rf json -rff target/jmh-results.json
Copy-Item target/jmh-results.json benchmarks/results/jmh-results.json
```

The benchmark writes its generated output to `target/jmh-results.json`. The
committed benchmark artifact is `benchmarks/results/jmh-results.json`, copied
from that generated output without changing the measurements.

## Known limitations

The implementation does not provide business-day calendars or holiday
adjustments, monthly coupons, non-US 30/360 variants, configurable ACT/ACT
market variants such as ICMA, floating-rate bonds, amortizing bonds, callable
bonds, sinking funds, live market data, persistence, or HTTP load testing.

The demand result is only a model-driven estimate. The combined workflow uses
clean price as its current price by explicit assumption. Prices and yields use
`BigDecimal` for monetary accumulation, while fractional powers and parts of
the YTM solver use `double`; results are rounded to the scales implemented by
the services.

## Verification and benchmarks

The existing test reports show 49 tests passing with no failures or errors.
JMH 1.37 was configured with two 1-second warm-ups, three 1-second
measurements, two forks, and one thread. The JSON contains average-time and
throughput records for all four operations across nine scenarios. Representative
average times are 0.281 µs/op for annual short `bondPrice`, 3.911 µs/op for
annual medium `bondPrice`, 12.558 µs/op for annual long `bondPrice`, 56.024
µs/op for annual long `ytm`, 121.392 µs/op for quarterly long
`completeValuation`, and 287.702 µs/op for quarterly long `ytm`. The quarterly
medium `demand` result is high variance (8.263 ± 54.318 µs/op) and should not
be treated as a stable baseline. These are service-level microbenchmarks, not
HTTP throughput or production-load measurements.
