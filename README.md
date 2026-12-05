# High-Precision Bond Pricing Engine

## Overview

This Spring Boot application prices fixed-rate bonds from contractual terms, settlement date, day-count convention, and yield. It generates future cash flows, discounts them with high-precision `BigDecimal` arithmetic, separates dirty and clean prices, calculates accrued interest, solves for yield to maturity (YTM), and estimates demand from a supplied price-elasticity model.

The engine is deterministic and intended for repeatable valuation calculations, API integration, testing, and benchmarking. It does not connect to live market data.

## Supported Financial Functionality

`BondModels.BondInput` represents a fixed-rate, non-amortizing bond. Supported coupon frequencies are `ANNUAL`, `SEMI_ANNUAL`, and `QUARTERLY`. Supported day-count conventions are:

- `ACT_365`: Actual days divided by 365.
- `ACT_ACT`: Actual days split across calendar years, using 365 or 366 for each year.
- `THIRTY_360`: US 30/360 (NASD) month-end rules.

Bond schedules support issue-to-maturity terms up to 300 years. At quarterly frequency, this allows up to approximately 1,200 scheduled cash flows; longer terms are rejected with HTTP 400.

Face value is limited to 10,000 significant digits and a decimal magnitude exponent from -10,000 through 10,000. The limit is checked before coupon amount arithmetic.

`BondPricingEngine` generates scheduled coupon cash flows, handles an irregular final coupon period, preserves end-of-month schedules, and includes principal in the maturity cash flow. It calculates dirty price, clean price, and accrued interest.

Yield is nominal annual yield compounded at the bond's coupon frequency. Each future cash flow is discounted using:

\[
P=\sum_{i=1}^{n}\frac{CF_i}{(1+y/m)^{m t_i}}
\]

Where:

- \(P\) = Present value of the bond.
- \(CF_i\) = Cash flow at payment period \(i\).
- \(y\) = Nominal annual yield.
- \(m\) = Number of coupon payments per year.
- \(t_i\) = Settlement-to-payment year fraction under the selected day-count convention.

The YTM solver uses the same convention and its matching analytical derivative, with safeguarded Newton-Raphson iterations and a bisection fallback.

`DemandCalculator` uses the constant-elasticity model:

\[
Q = Q_0 \times (P / P_0)^{-e}
\]

Where:

- `Q0` = Reference demand.
- `P0` = Reference price.
- `P` = Current price.
- `e` = Price elasticity.

This is a parametric estimate based on supplied assumptions, not investor order-book data or a live market-demand prediction.

## Architecture

- `controller.BondPricingController` exposes the REST endpoints and maps invalid request exceptions to HTTP 400 responses.
- `engine.BondPricingEngine` owns cash-flow generation, discounting, accrued interest, clean/dirty price calculations, and YTM solving.
- `convention.DayCountStrategy` selects the implemented day-count strategy.
- `demand.DemandCalculator`, `DemandInput`, and `DemandOutput` implement and represent the demand model.
- `workflow.BondValuationDemandService`, `ValuationDemandInput`, and `ValuationDemandOutput` coordinate valuation and demand. The combined workflow deliberately uses calculated clean price as current demand price; this is a modelling assumption, not a universal market rule.
- `model.BondModels` contains records for bond inputs, cash flows, payment frequencies, conventions, and pricing output.
- Validation is performed by record constructors and service methods. The controller returns an `{"error": "..."}` body for handled bad requests.
- Unit tests cover engine, convention, solver, demand, and edge cases. `BondPricingControllerIntegrationTest` covers the HTTP layer.

### Automated Tests

The project follows the standard Maven directory structure. All automated unit and integration tests are located in:

```text
src/test/java
```

The test suite contains 92 automated tests covering pricing, day-count conventions, YTM calculations, demand calculations, validation, and edge cases.

Run the tests from the project root using:

```powershell
mvn clean test
```

The root-level `tests/` directory contains the sample evaluation input file `sample_request.json`.

## REST API

All requests use `Content-Type: application/json` and are rooted at `/api/v1/bonds`.

The examples use this bond:

```json
{
  "faceValue": 1000,
  "couponRate": 0.05,
  "issueDate": "2023-01-01",
  "maturityDate": "2028-01-01",
  "settlementDate": "2024-01-01",
  "frequency": "ANNUAL",
  "dayCountConvention": "ACT_365"
}
```

### `POST /api/v1/bonds/price?yield=0.05`

Prices the request bond and returns a JSON number containing dirty price. The nominal annual `yield` is compounded at the bond's `frequency`.

```powershell
# Save the bond JSON above as bond.json first.
curl.exe -X POST "http://localhost:8080/api/v1/bonds/price?yield=0.05" `
  -H "Content-Type: application/json" --data-binary "@bond.json"
```

Example response for the integration-test bond: `101.210311`.

`yield` must be finite and greater than `-1`.

### `POST /api/v1/bonds/ytm?targetPrice=101.210311`

Solves for the YTM that reproduces the supplied dirty price. The returned nominal annual yield uses the bond's coupon frequency for compounding, matching the `/price` endpoint.

```powershell
# Reuse bond.json from the previous example.
curl.exe -X POST "http://localhost:8080/api/v1/bonds/ytm?targetPrice=101.210311" `
  -H "Content-Type: application/json" --data-binary "@bond.json"
```

Example response: `0.05` (approximately).

`targetPrice` must be finite and greater than zero; unsolvable targets return HTTP 400.

### `POST /api/v1/bonds/valuation?marketYield=0.05`

Returns dirty price, clean price, accrued interest, and the market yield.

Example response:

```json
{
  "dirtyPrice": 101.210311,
  "cleanPrice": 99.977434,
  "accruedInterest": 1.232877,
  "marketYield": 0.05
}
```

### `POST /api/v1/bonds/demand`

Accepts `referenceDemand`, `referencePrice`, `currentPrice`, and `elasticity`.

```json
{
  "referenceDemand": 100,
  "referencePrice": 100,
  "currentPrice": 120,
  "elasticity": 1
}
```

Response:

```json
{
  "referenceDemand": 100,
  "referencePrice": 100,
  "currentPrice": 120,
  "elasticity": 1,
  "estimatedDemand": 83.333333333333
}
```

All demand quantities and prices must be positive; elasticity must be non-negative. Demand is evaluated in the logarithmic domain with `BigDecimal`; inputs are limited to 480 significant digits and decimal exponents from -10,000 to 10,000. Estimated demand is returned to 12 decimal places, and values below that output resolution are rejected instead of silently becoming zero.

### `POST /api/v1/bonds/valuation-demand`

Accepts a `bond`, `marketYield`, `referenceDemand`, `referencePrice`, and `elasticity`. It returns valuation fields plus demand fields, including `currentPriceUsedForDemand`.

```json
{
  "bond": {
    "faceValue": 100,
    "couponRate": 0.05,
    "issueDate": "2023-01-01",
    "maturityDate": "2024-01-01",
    "settlementDate": "2023-04-01",
    "frequency": "ANNUAL",
    "dayCountConvention": "ACT_365"
  },
  "marketYield": 0.05,
  "referenceDemand": 100,
  "referencePrice": 100,
  "elasticity": 1
}
```

The integration-test response is:

```json
{
  "dirtyPrice": 101.210311,
  "cleanPrice": 99.977434,
  "accruedInterest": 1.232877,
  "marketYield": 0.05,
  "referenceDemand": 100,
  "referencePrice": 100,
  "currentPriceUsedForDemand": 99.977434,
  "elasticity": 1,
  "estimatedDemand": 100.022571093393
}
```

Malformed JSON, missing query parameters, null fields, invalid dates, invalid financial values, and invalid enum values produce HTTP 400 with an `error` field.

## Build and Run

The project targets Java 17 bytecode (`java.version` in `pom.xml`) and runs on Java 17. Compilation uses `proc=full` for JMH annotation processing, which requires JDK 21 or later; install JDK 21+ and Maven 3.10.2 or later to build.

The sample runner requires PowerShell 7 and uses the `mvn` and `java` commands available on `PATH`.

From the repository root, run the complete clean-build and sample-evaluation workflow with one command:

```powershell
.\scripts\run-sample.ps1
```

Windows PowerShell 7 can invoke the script directly as shown above. On Windows when script execution policy prevents direct invocation, run:

```powershell
pwsh -NoProfile -File .\scripts\run-sample.ps1
```

On other platforms with PowerShell 7, run the equivalent command from the repository root:

```powershell
pwsh -NoProfile -File ./scripts/run-sample.ps1
```

The script:

1. Runs `mvn clean package`, including the full Maven test phase.
2. Launches the packaged Spring Boot JAR.
3. Posts `tests/sample_request.json` to `/api/v1/bonds/price?yield=0.06`.
4. Verifies both a successful HTTP status and a finite, positive JSON numeric price.
5. Stops the Java process it started after the check, including when a step fails.

It measures the complete workflow and reports failure if build, startup, request, validation, and cleanup take more than 180 seconds. This timing assumes Maven dependencies are available locally or can be downloaded promptly; a cold cache or slow network can affect the elapsed time.

The optional `-Port` parameter requests a specific port, for example:

```powershell
.\scripts\run-sample.ps1 -Port 18080
```

With no parameter, Spring Boot uses `server.port=0` and the operating system assigns an available port. If a requested port is already occupied, the script reports that and falls back to an OS-assigned port; it never stops another process. Other clients can continue to use the REST API on the configured port. A direct `mvn spring-boot:run` uses Spring Boot's default port unless configured separately.

### Docker

The Docker image builds with Maven on Java 21 and runs the application with Java 17, exposing port 8080. The build stage uses `-DskipTests`, so the image build does not run the test suite.

From the project root, build the image and start a test container:

```powershell
docker build -t bond-pricing-engine .
docker run -d --name bond-pricing-engine -p 8080:8080 bond-pricing-engine
```

Send a sample request using the API commands above. Stop and remove the container when finished:

```powershell
docker stop bond-pricing-engine
docker rm bond-pricing-engine
```

### JMH Benchmarks

The benchmark source is under `src/jmh/java`. Run from the project root:

```powershell
mvn -Pbenchmarks clean package
```

The benchmark writes its generated output to `target/jmh-results.json`. The committed benchmark artifact is `benchmarks/results/jmh-results.json`, copied from that generated output without changing the measurements.

## Known Limitations

The implementation does not provide business-day calendars or holiday adjustments, monthly coupons, non-US 30/360 variants, configurable ACT/ACT market variants such as ICMA, floating-rate bonds, amortizing bonds, callable bonds, sinking funds, live market data, persistence, or HTTP load testing.

The demand result is only a model-driven estimate. The combined workflow uses clean price as its current price by explicit assumption.

Direct six-decimal prices use outward-rounded decimal intervals for logarithm and exponential evaluation. Precision increases from 32 to at most 512 decimal digits until both interval endpoints round to the same `HALF_EVEN` value; unresolved results are rejected with a handled error. Exact decimal cases, including exact ties, are evaluated directly.

Cash-flow amounts and computed PV contributions may span at most 10,000 decimal scale places before exact accumulation; wider spans are rejected before summation to avoid excessive allocation. A contribution outside `BigDecimal`'s representable exponent range is rejected.

Yields must be finite and greater than `-1`; YTM expands its search bracket across the finite `double` yield range. YTM solving uses finite-precision iterative calculations. The yield's decimal numerical value is the shortest round-tripping decimal representation returned by `Double.toString`; the discount base is formed from that value and the coupon frequency with outward-rounded decimal division.

Output amounts are limited to magnitude `10^10000` and 10,000 unscaled coefficient digits. Amounts outside either limit are rejected before rounding or scale expansion.

## Verification and Benchmarks

The verified Maven test run passed 92 tests with no failures or errors.

JMH 1.37 was configured with two 1-second warm-ups, three 1-second measurements, two forks, and one thread. The JSON contains average-time and throughput records for all four operations across nine scenarios.

Representative average times are:

- 0.281 µs/op for annual short `bondPrice`.
- 3.911 µs/op for annual medium `bondPrice`.
- 12.558 µs/op for annual long `bondPrice`.
- 56.024 µs/op for annual long `ytm`.
- 121.392 µs/op for quarterly long `completeValuation`.
- 287.702 µs/op for quarterly long `ytm`.

The quarterly medium `demand` result is high variance (8.263 ± 54.318 µs/op) and should not be treated as a stable baseline.

These are service-level microbenchmarks, not HTTP throughput or production-load measurements. The checked-in JSON does not record its source revision, so these results cannot be tied to a specific commit from the available artifact.
