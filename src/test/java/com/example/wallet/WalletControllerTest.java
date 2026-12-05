package com.example.wallet;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class WalletControllerTest {
    @Autowired
    private MockMvc mockMvc;

    @Test
    void createsDepositsAndReturnsBalanceWithExpectedStatuses() throws Exception {
        String response = mockMvc.perform(post("/api/wallets"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.balancePaise").value(0))
                .andReturn().getResponse().getContentAsString();
        String id = response.replaceAll(".*\\\"id\\\":\\\"([^\\\"]+)\\\".*", "$1");

        mockMvc.perform(post("/api/wallets/{id}/deposits", id)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amountPaise\":250}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(250));
        mockMvc.perform(get("/api/wallets/{id}", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balancePaise").value(250));
    }

    @Test
    void returnsUsefulStatusesForInvalidTransfersAndUnknownWallets() throws Exception {
        String from = createWallet();
        String to = createWallet();

        mockMvc.perform(post("/api/wallets/transfers").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromWalletId\":\"" + from + "\",\"toWalletId\":\"" + to
                                + "\",\"amountPaise\":10}"))
                .andExpect(status().isConflict());
        mockMvc.perform(post("/api/wallets/transfers").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fromWalletId\":\"" + from + "\",\"toWalletId\":\"" + from
                                + "\",\"amountPaise\":10}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/wallets/{id}/deposits", "missing")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amountPaise\":5}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/wallets/{id}/deposits", from)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"amountPaise\":0}"))
                .andExpect(status().isBadRequest());
    }

    private String createWallet() throws Exception {
        String json = mockMvc.perform(post("/api/wallets"))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.replaceAll(".*\\\"id\\\":\\\"([^\\\"]+)\\\".*", "$1");
    }
}
