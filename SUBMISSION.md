Problem 1 – High-Precision Bond Pricing Engine

Candidate Name: Selvam S

Institution & Roll Identifier: Anna University, MIT Campus | 2023503023

GitHub Repository Link: https://github.com/Selvam102005/bond-pricing-engine

Target Commit Hash: 35df846a064e77ede0ad54be88c60f9f38ac6826

# 1. Problem Definition

Bond valuation requires deterministic cash-flow generation, discounting, accrued-interest handling, and careful day-count conventions. Small convention errors can change price, yield, and demand results, so the calculation rules must be explicit and testable.

# 2. Solution Approach with Use Case

The Spring Boot engine prices fixed-rate bonds, calculates clean and dirty prices and accrued interest, solves YTM with safeguarded Newton-Raphson and bisection fallback, and estimates demand with `Q = Q0 × (P / P0)^(-e)`. A portfolio client can submit a bond, market yield, and demand assumptions to the valuation-demand workflow. For example, the tested bond returns dirty price 101.210311, clean price 99.977434, and accrued interest 1.232877.

# 3. User Interface Design

No frontend UI was developed. The application exposes five REST APIs. Clients can call them through Postman, PowerShell `curl.exe`, or any HTTP client using JSON request bodies and query parameters where required.

# 4. System Architecture & Technical Approach

`BondPricingController` exposes the API and maps handled invalid requests to HTTP 400. `BondPricingEngine` generates coupon and maturity cash flows, applies `DayCountStrategy`, discounts with `BigDecimal`, calculates accrued/clean/dirty values, and solves YTM. `DemandCalculator` implements constant elasticity. `BondValuationDemandService` coordinates valuation and demand, using clean price as current demand price by explicit modelling assumption. `BondModels` and workflow/demand records define the data structures. Unit and Spring MVC integration tests cover calculations, APIs, validation, and edge cases.

# 5. Invariants, Concurrency & Edge Conditions

Tests verify clean price plus accrued interest equals dirty price at the implemented six-decimal tolerance; YTM repricing reproduces the target price within tested tolerance; higher yield lowers price in tested cases; demand decreases when price rises and increases when price falls; repeated calculations and workflow requests are deterministic; and invalid dates, prices, yields, nulls, malformed JSON, unsupported enum values, short maturities, long maturities, final stubs, and maturity settlement are handled. No untested concurrency or stress testing is claimed.

# 6. Empirical Benchmarks & Performance Metrics

JMH 1.37 measured four service operations across annual, semiannual, and quarterly one-, ten-, and thirty-year fixtures. Configuration was two 1-second warm-ups, three 1-second measurements, two forks, and one thread. The result contains both average time and throughput. The run used OpenJDK/Temurin 25.0.2 and Maven 3.10.2 on Windows NT 10.0 build 26200, reported as Windows 11 by Maven; the CPU was an AMD Ryzen 5 5600H. Representative average times were annual `bondPrice`: 0.281, 3.911, and 12.558 µs/op for short, medium, and long; annual long `ytm`: 56.024 µs/op; quarterly long `completeValuation`: 121.392 µs/op; and quarterly long `ytm`: 287.702 µs/op. Quarterly-medium `demand` was high variance at 8.263 ± 54.318 µs/op. These are service-level microbenchmarks, not HTTP throughput or production-load measurements.

# 7. Trade-Off Analysis & Scalability Limits

The scope is fixed-rate, non-amortizing bonds with annual, semiannual, or quarterly coupons and ACT/365, ACT/ACT, or US 30/360. `BigDecimal` supports monetary accumulation, but fractional powers and parts of YTM use `double`. Iterative YTM is flexible but costs more as cash-flow count grows. Constant elasticity is transparent but assumption-driven. There is no live market data, database persistence, or HTTP load testing. Longer maturities, more frequent coupons, and concurrent requests increase cash-flow and numerical work. Future improvements could add calendars, more bond types, persistence, and load testing.

# 8. AI Assistance Audit Log

AI coding assistance was used to inspect project structure and formulas, identify financial calculation risks, suggest test cases, implement REST and workflow behavior, structure JMH benchmarks, and draft documentation. During development, an initial implementation omitted principal repayment from the maturity cash flow. This understated bond value and broke valuation correctness because the final payment contained coupon but not face value. The defect was identified during review/testing, the production cash-flow generation was corrected to add principal at maturity, and regression coverage was added in `includesPrincipalAndFinalStubForIrregularMaturity` and maturity-settlement tests. The current automated suite confirms the corrected behavior.
