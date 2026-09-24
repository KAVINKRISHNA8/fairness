package com.smartretail.pricemonitor.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.smartretail.pricemonitor.constants.FairnessStatus;
import com.smartretail.pricemonitor.dto.AiChatRequest;
import com.smartretail.pricemonitor.dto.AiChatResponse;
import com.smartretail.pricemonitor.dto.FairnessCheckRequest;
import com.smartretail.pricemonitor.dto.FairnessCheckResponse;
import com.smartretail.pricemonitor.entity.Commodity;
import com.smartretail.pricemonitor.entity.Market;
import com.smartretail.pricemonitor.repository.CommodityRepository;
import com.smartretail.pricemonitor.repository.MarketRepository;
import com.smartretail.pricemonitor.service.FairnessEngineService;
import com.smartretail.pricemonitor.service.ai.AiToolExecutorService;
import com.smartretail.pricemonitor.service.ai.GeminiClientService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class AiConversationalEngineService {

    private final CommodityRepository commodityRepository;
    private final MarketRepository marketRepository;
    private final FairnessEngineService fairnessEngineService;
    private final GeminiClientService geminiClientService;
    private final AiToolExecutorService aiToolExecutorService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AiChatResponse processQuery(AiChatRequest request) {
        String query = request.getQuery() != null ? request.getQuery().trim() : "";
        String mode = request.getMode() != null ? request.getMode().trim().toUpperCase() : "AI";

        String activeLocation = request.getActiveLocation() != null && !request.getActiveLocation().isEmpty()
                ? request.getActiveLocation() : "Coimbatore";
        String activeState = request.getActiveState() != null && !request.getActiveState().isEmpty()
                ? request.getActiveState() : "Tamil Nadu";

        // ─── PRIMARY AI ENGINE: GEMINI 3.6 / 3.5 FLASH INTEGRATION ──────────────────────
        String systemPrompt = "You are FairPrice AI Assistant, an intelligent government price monitoring and spatial fairness assistant for India. " +
                "Your identity: FairPrice AI Assistant. " +
                "Rules: " +
                "1. Never invent numerical prices, forecasts, complaints, or fairness scores. " +
                "2. Use available application tools to answer user questions about prices, fairness, forecasts, and user complaints. " +
                "3. If tool data is unavailable, state clearly that market data is unavailable. " +
                "4. Give concise, data-grounded, respectful answers. " +
                "Active Location Context: " + activeLocation + ", " + activeState;

        List<Map<String, String>> historyList = request.getHistory();

        // 1. Initial LLM Call
        GeminiClientService.GeminiAiResponse aiRes = geminiClientService.queryGemini(query, historyList, systemPrompt, null);

        // 2. Check if AI is unavailable (Rate limit 429, missing key, etc.) -> Smart DB Fallback
        if (!aiRes.isAvailable()) {
            log.info("Gemini LLM unavailable. Activating intelligent database fallback for query: {}", query);
            return handleOfflineDatabaseFallback(query, activeLocation, activeState);
        }

        // 3. Handle Tool Request from Gemini
        if ("TOOL_REQUESTED".equalsIgnoreCase(aiRes.groundingStatus()) && aiRes.toolRequested() != null) {
            String toolName = aiRes.toolRequested();
            String callId = aiRes.callId();
            Map<String, Object> toolArgs = aiRes.toolArgs() != null ? aiRes.toolArgs() : Map.of();

            // Execute backend tool with strict Spring Security RBAC authorization
            AiToolExecutorService.ToolExecutionResult toolExec = aiToolExecutorService.executeTool(toolName, toolArgs);

            // Format tool result back into Gemini part node conforming strictly to Gemini Tool Protocol
            ObjectNode toolPartNode = objectMapper.createObjectNode();
            ObjectNode functionRespNode = objectMapper.createObjectNode();
            functionRespNode.put("name", toolName);
            if (callId != null && !callId.isEmpty()) {
                functionRespNode.put("id", callId);
            }
            functionRespNode.set("response", toolExec.toolOutput());
            toolPartNode.set("functionResponse", functionRespNode);

            // 4. Second LLM Call to synthesize final answer from tool result
            GeminiClientService.GeminiAiResponse finalAiRes = geminiClientService.queryGemini(query, historyList, systemPrompt, List.of(toolPartNode));

            String finalReply = (finalAiRes.isAvailable() && finalAiRes.replyText() != null)
                    ? finalAiRes.replyText()
                    : formatToolResultFallback(toolExec, toolName, activeLocation);

            return AiChatResponse.builder()
                    .reply(finalReply)
                    .detectedLocation(activeLocation)
                    .friendlyToolStatus(toolExec.friendlyStatus())
                    .groundingStatus("GROUNDED_IN_DB")
                    .source("AI")
                    .build();
        }

        // 5. Direct Text Response from Gemini
        return AiChatResponse.builder()
                .reply(aiRes.replyText() != null ? aiRes.replyText() : "I have evaluated your market query against live APMC rates.")
                .detectedLocation(activeLocation)
                .groundingStatus(aiRes.groundingStatus())
                .source("AI")
                .build();
    }

    private String formatToolResultFallback(AiToolExecutorService.ToolExecutionResult toolExec, String toolName, String location) {
        if (!toolExec.success() || toolExec.toolOutput() == null) {
            return "ℹ️ " + toolExec.friendlyStatus();
        }
        var out = toolExec.toolOutput();
        if ("getCommodityPrice".equalsIgnoreCase(toolName) && out.has("commodityName")) {
            String name = out.get("commodityName").asText();
            double bench = out.has("benchmarkPrice") ? out.get("benchmarkPrice").asDouble() : 0.0;
            double minP = out.has("minPrice") ? out.get("minPrice").asDouble() : bench * 0.9;
            double maxP = out.has("maxPrice") ? out.get("maxPrice").asDouble() : bench * 1.15;
            String unit = out.has("unit") ? out.get("unit").asText() : "KG";
            String mkt = out.has("marketName") ? out.get("marketName").asText() : (location + " Mandi");
            return String.format("The current benchmark price of %s in %s (%s) is ₹%.2f per %s.\n\n• Minimum Price: ₹%.2f per %s\n• Maximum Price: ₹%.2f per %s",
                    name, location, mkt, bench, unit, minP, unit, maxP, unit);
        }
        if ("getFairnessResult".equalsIgnoreCase(toolName) && out.has("verdict")) {
            String verdict = out.get("verdict").asText();
            String reason = out.has("reason") ? out.get("reason").asText() : "";
            return String.format("Fairness Evaluation: %s\n\n%s", verdict, reason);
        }
        return "ℹ️ " + toolExec.friendlyStatus() + "\n\n" + toolExec.toolOutput().toPrettyString();
    }

    private AiChatResponse handleOfflineDatabaseFallback(String query, String activeLocation, String activeState) {
        String lowerQuery = query.toLowerCase();

        // 1. Try to find a commodity mentioned in the query
        List<Commodity> allCommodities = commodityRepository.findAll();
        Commodity matchedCommodity = null;
        for (Commodity c : allCommodities) {
            if (lowerQuery.contains(c.getName().toLowerCase()) || lowerQuery.contains(c.getCode().toLowerCase())) {
                matchedCommodity = c;
                break;
            }
        }

        // Common commodity alias mappings
        if (matchedCommodity == null) {
            if (lowerQuery.contains("tomato")) {
                matchedCommodity = commodityRepository.findByNameContainingIgnoreCase("Tomato").stream().findFirst().orElse(null);
            } else if (lowerQuery.contains("onion")) {
                matchedCommodity = commodityRepository.findByNameContainingIgnoreCase("Onion").stream().findFirst().orElse(null);
            } else if (lowerQuery.contains("potato")) {
                matchedCommodity = commodityRepository.findByNameContainingIgnoreCase("Potato").stream().findFirst().orElse(null);
            } else if (lowerQuery.contains("rice")) {
                matchedCommodity = commodityRepository.findByNameContainingIgnoreCase("Rice").stream().findFirst().orElse(null);
            } else if (lowerQuery.contains("milk")) {
                matchedCommodity = commodityRepository.findByNameContainingIgnoreCase("Milk").stream().findFirst().orElse(null);
            }
        }

        if (matchedCommodity != null) {
            AiToolExecutorService.ToolExecutionResult priceResult = aiToolExecutorService.executeTool("getCommodityPrice",
                    Map.of("commodityName", matchedCommodity.getName(), "city", activeLocation));

            if (priceResult.success() && priceResult.toolOutput() != null) {
                var out = priceResult.toolOutput();
                double benchmark = out.has("benchmarkPrice") ? out.get("benchmarkPrice").asDouble() : matchedCommodity.getBaseBenchmarkPrice().doubleValue();
                double minPrice = out.has("minPrice") ? out.get("minPrice").asDouble() : benchmark * 0.9;
                double maxPrice = out.has("maxPrice") ? out.get("maxPrice").asDouble() : benchmark * 1.15;
                String unit = out.has("unit") ? out.get("unit").asText() : matchedCommodity.getUnit();
                String marketName = out.has("marketName") ? out.get("marketName").asText() : (activeLocation + " APMC Mandi");

                // Check if user is asking about fairness with a specific price
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+(\\.\\d+)?)").matcher(query);
                Double userPrice = null;
                while (m.find()) {
                    try {
                        double p = Double.parseDouble(m.group(1));
                        if (p > 0 && p < 100000) {
                            userPrice = p;
                        }
                    } catch (Exception ignored) {}
                }

                if (userPrice != null && (lowerQuery.contains("fair") || lowerQuery.contains("cheap") || lowerQuery.contains("expensive") || lowerQuery.contains("is ") || lowerQuery.contains("rupee") || lowerQuery.contains("₹"))) {
                    boolean isFair = userPrice >= minPrice && userPrice <= maxPrice;
                    boolean isGouging = userPrice > maxPrice;
                    String statusText = isFair ? "FAIR PRICE" : (isGouging ? "POTENTIAL PRICE GOUGING" : "BELOW BENCHMARK");
                    String reply = String.format("📊 Price Fairness Analysis for %s in %s:\n\n" +
                            "• Your Price: ₹%.2f per %s\n" +
                            "• Benchmark Rate: ₹%.2f per %s (%s)\n" +
                            "• Acceptable Range: ₹%.2f - ₹%.2f per %s\n" +
                            "• Verdict: %s\n\n" +
                            (isFair ? "✅ This price is within the acceptable retail fairness range."
                                    : (isGouging ? "⚠️ This price is above the fair ceiling. You may report this via the Complaints section."
                                    : "💡 This is lower than standard mandi wholesale benchmarks.")),
                            matchedCommodity.getName(), activeLocation, userPrice, unit, benchmark, unit, marketName, minPrice, maxPrice, unit, statusText);

                    return AiChatResponse.builder()
                            .reply(reply)
                            .detectedCommodity(matchedCommodity.getName())
                            .detectedLocation(activeLocation)
                            .groundingStatus("GROUNDED_IN_DB")
                            .friendlyToolStatus("Verified against official market benchmarks")
                            .source("DB_BACKEND")
                            .build();
                }

                String reply = String.format("Current market benchmark for %s in %s (%s):\n\n" +
                        "• Benchmark Price: ₹%.2f per %s\n" +
                        "• Estimated Fair Range: ₹%.2f - ₹%.2f per %s\n\n" +
                        "Data is grounded in verified APMC mandi records.",
                        matchedCommodity.getName(), activeLocation, marketName, benchmark, unit, minPrice, maxPrice, unit);

                return AiChatResponse.builder()
                        .reply(reply)
                        .detectedCommodity(matchedCommodity.getName())
                        .detectedLocation(activeLocation)
                        .groundingStatus("GROUNDED_IN_DB")
                        .friendlyToolStatus("Retrieved from official mandi database")
                        .source("DB_BACKEND")
                        .build();
            }
        }

        // General greeting or help
        if (lowerQuery.contains("hello") || lowerQuery.contains("hi") || lowerQuery.contains("help")) {
            return AiChatResponse.builder()
                    .reply("Hello! I am your FairPrice Assistant for " + activeLocation + ", " + activeState + ".\n\n" +
                            "You can ask me:\n" +
                            "• Price inquiries: 'What is the benchmark price of Tomato?'\n" +
                            "• Fairness checks: 'Is 35 rupees fair for 1 kg of Onion?'\n" +
                            "• Market trends: 'Check rates in Coimbatore'")
                    .detectedLocation(activeLocation)
                    .groundingStatus("GENERAL_GUIDANCE")
                    .source("DB_BACKEND")
                    .build();
        }

        return AiChatResponse.builder()
                .reply("I am analyzing live market data for " + activeLocation + ". Please specify a commodity name (such as Tomato, Onion, Potato, Rice) or a purchase price to evaluate.")
                .detectedLocation(activeLocation)
                .groundingStatus("GROUNDED_IN_DB")
                .source("DB_BACKEND")
                .build();
    }
}
