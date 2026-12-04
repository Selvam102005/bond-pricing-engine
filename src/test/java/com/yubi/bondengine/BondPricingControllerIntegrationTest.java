package com.yubi.bondengine;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class BondPricingControllerIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    private static final String VALID_BOND = """
            {
              "faceValue": 100,
              "couponRate": 0.05,
              "issueDate": "2023-01-01",
              "maturityDate": "2024-01-01",
              "settlementDate": "2023-04-01",
              "frequency": "ANNUAL",
              "dayCountConvention": "ACT_365"
            }
            """;

    private static final String VALID_DEMAND = """
            {
              "referenceDemand": 100,
              "referencePrice": 100,
              "currentPrice": 100,
              "elasticity": 1
            }
            """;

    private static final String VALID_VALUATION_DEMAND = """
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
            """;

    @Test
    void returnsDetailedValuationForValidRequest() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation")
                        .param("marketYield", "0.05")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BOND))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dirtyPrice").isNumber())
                .andExpect(jsonPath("$.cleanPrice").isNumber())
                .andExpect(jsonPath("$.accruedInterest").isNumber())
                .andExpect(jsonPath("$.marketYield").value(0.05));
    }

    @Test
    void rejectsInvalidBondInput() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation")
                        .param("marketYield", "0.05")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void rejectsInvalidMarketYield() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation")
                        .param("marketYield", "-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BOND))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void rejectsMissingMarketYield() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BOND))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void rejectsMalformedJson() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation")
                        .param("marketYield", "0.05")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void preservesExistingPriceEndpointContract() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/price")
                        .param("yield", "0.05")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BOND))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isNumber());
    }

    @Test
    void returnsDemandForValidRequest() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_DEMAND))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.referenceDemand").value(100))
                .andExpect(jsonPath("$.referencePrice").value(100))
                .andExpect(jsonPath("$.currentPrice").value(100))
                .andExpect(jsonPath("$.elasticity").value(1))
                .andExpect(jsonPath("$.estimatedDemand").value(100));
    }

    @Test
    void priceIncreaseProducesLowerDemand() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_DEMAND.replace("\"currentPrice\": 100", "\"currentPrice\": 120")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.estimatedDemand").value(83.333333333333));
    }

    @Test
    void priceDecreaseProducesHigherDemand() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_DEMAND.replace("\"currentPrice\": 100", "\"currentPrice\": 80")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.estimatedDemand").value(125));
    }

    @Test
    void zeroElasticityKeepsDemandConstant() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_DEMAND
                                .replace("\"currentPrice\": 100", "\"currentPrice\": 250")
                                .replace("\"elasticity\": 1", "\"elasticity\": 0")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.estimatedDemand").value(100));
    }

    @Test
    void rejectsInvalidDemandInput() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_DEMAND.replace("\"referenceDemand\": 100", "\"referenceDemand\": 0")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void rejectsMalformedDemandJson() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void returnsCombinedValuationAndDemand() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation-demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_VALUATION_DEMAND))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dirtyPrice").isNumber())
                .andExpect(jsonPath("$.cleanPrice").isNumber())
                .andExpect(jsonPath("$.accruedInterest").isNumber())
                .andExpect(jsonPath("$.estimatedDemand").isNumber())
                .andExpect(jsonPath("$.currentPriceUsedForDemand").value(99.977434))
                .andExpect(jsonPath("$.cleanPrice").value(99.977434));
    }

    @Test
    void combinedWorkflowUsesCleanPriceAsDemandCurrentPrice() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation-demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_VALUATION_DEMAND))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.currentPriceUsedForDemand").value(99.977434))
                .andExpect(jsonPath("$.dirtyPrice").value(101.210311));
    }

    @Test
    void rejectsInvalidCombinedBondInput() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation-demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_VALUATION_DEMAND.replace("\"faceValue\": 100", "\"faceValue\": 0")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void rejectsInvalidCombinedMarketYield() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation-demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_VALUATION_DEMAND.replace("\"marketYield\": 0.05", "\"marketYield\": -1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void rejectsInvalidCombinedDemandAssumptions() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation-demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_VALUATION_DEMAND.replace("\"referenceDemand\": 100", "\"referenceDemand\": 0")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void rejectsMalformedCombinedJson() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation-demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void preservesExistingYtmEndpointContract() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/ytm")
                        .param("targetPrice", "100")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BOND))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isNumber());
    }

    @Test
    void returnsValidYtmAndYtmRepricesToOriginalTarget() throws Exception {
        MvcResult ytmResult = mockMvc.perform(post("/api/v1/bonds/ytm")
                        .param("targetPrice", "100")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BOND))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isNumber())
                .andReturn();

        String ytm = ytmResult.getResponse().getContentAsString();
        mockMvc.perform(post("/api/v1/bonds/price")
                        .param("yield", ytm)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BOND))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").value(100.0));
    }

    @Test
    void rejectsInvalidYtmTargetPrice() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/ytm")
                        .param("targetPrice", "0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BOND))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void rejectsMissingYtmTargetPrice() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/ytm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_BOND))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void rejectsInvalidYtmBondInput() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/ytm")
                        .param("targetPrice", "100")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").isString());
    }

    @Test
    void valuationDemandMaintainsCleanAccruedDirtyInvariant() throws Exception {
        mockMvc.perform(post("/api/v1/bonds/valuation-demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_VALUATION_DEMAND))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dirtyPrice").value(101.210311))
                .andExpect(jsonPath("$.cleanPrice").value(99.977434))
                .andExpect(jsonPath("$.accruedInterest").value(1.232877))
                .andExpect(jsonPath("$.currentPriceUsedForDemand").value(99.977434));
    }

    @Test
    void repeatedValuationDemandRequestsAreDeterministic() throws Exception {
        String first = mockMvc.perform(post("/api/v1/bonds/valuation-demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_VALUATION_DEMAND))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        String second = mockMvc.perform(post("/api/v1/bonds/valuation-demand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_VALUATION_DEMAND))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertEquals(first, second);
    }
}
