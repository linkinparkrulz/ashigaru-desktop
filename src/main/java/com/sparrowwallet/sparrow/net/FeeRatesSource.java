package com.sparrowwallet.sparrow.net;

import com.google.gson.annotations.SerializedName;
import com.sparrowwallet.sparrow.AppServices;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public enum FeeRatesSource {
    ELECTRUM_SERVER("Server") {
        @Override
        public Map<Integer, Double> getBlockTargetFeeRates(Map<Integer, Double> defaultblockTargetFeeRates) {
            return Collections.emptyMap();
        }
    },
    //The bitcoinfees source was removed in T9; a config file that still names it reads as mempool.space
    @SerializedName(value = "MEMPOOL_SPACE", alternate = {"BITCOINFEES_EARN_COM"})
    MEMPOOL_SPACE("mempool.space") {
        @Override
        public Map<Integer, Double> getBlockTargetFeeRates(Map<Integer, Double> defaultblockTargetFeeRates) {
            //Only the onion address, only through Tor: without a Tor proxy (or offline) the server's own estimates are kept
            String url = "http://mempoolhqx4isw62xs7abwphsq7ldayuidyx2v2oethdhhj6mlo2r6ad.onion/api/v1/fees/recommended";
            return getThreeTierFeeRates(this, defaultblockTargetFeeRates, url);
        }

        @Override
        public boolean isThirdParty() {
            return true;
        }
    },
    MINIMUM("Minimum (1 sat/vB)") {
        @Override
        public Map<Integer, Double> getBlockTargetFeeRates(Map<Integer, Double> defaultblockTargetFeeRates) {
            Map<Integer, Double> blockTargetFeeRates = new LinkedHashMap<>();
            for(Integer blockTarget : defaultblockTargetFeeRates.keySet()) {
                blockTargetFeeRates.put(blockTarget, 1.0);
            }

            return blockTargetFeeRates;
        }
    };

    private static final Logger log = LoggerFactory.getLogger(FeeRatesSource.class);
    public static final int BLOCKS_IN_HALF_HOUR = 3;
    public static final int BLOCKS_IN_HOUR = 6;
    public static final int BLOCKS_IN_TWO_HOURS = 12;

    private final String name;

    FeeRatesSource(String name) {
        this.name = name;
    }

    public abstract Map<Integer, Double> getBlockTargetFeeRates(Map<Integer, Double> defaultblockTargetFeeRates);

    /** Whether the rates are asked of another service than the connected server, which may be slow or never answer */
    public boolean isThirdParty() {
        return false;
    }

    public String getName() {
        return name;
    }

    private static Map<Integer, Double> getThreeTierFeeRates(FeeRatesSource feeRatesSource, Map<Integer, Double> defaultblockTargetFeeRates, String url) {
        String refusal = TorOnly.refusal();
        if(refusal != null) {
            log.info("Fee rates not requested from " + feeRatesSource.getName() + ": " + refusal);
            return Collections.emptyMap();
        }
        if(log.isInfoEnabled()) {
            log.info("Requesting fee rates from " + url);
        }

        Map<Integer, Double> blockTargetFeeRates = new LinkedHashMap<>();
        HttpClientService httpClientService = AppServices.getHttpClientService();
        try {
            ThreeTierRates threeTierRates = feeRatesSource.getThreeTierRates(url, httpClientService);
            Double lastRate = null;
            for(Integer blockTarget : defaultblockTargetFeeRates.keySet()) {
                if(blockTarget < BLOCKS_IN_HALF_HOUR) {
                    blockTargetFeeRates.put(blockTarget, threeTierRates.fastestFee);
                } else if(blockTarget < BLOCKS_IN_HOUR) {
                    blockTargetFeeRates.put(blockTarget, threeTierRates.halfHourFee);
                } else if(blockTarget < BLOCKS_IN_TWO_HOURS || defaultblockTargetFeeRates.get(blockTarget) > threeTierRates.hourFee) {
                    blockTargetFeeRates.put(blockTarget, threeTierRates.hourFee);
                } else if(threeTierRates.minimumFee != null && defaultblockTargetFeeRates.get(blockTarget) < threeTierRates.minimumFee) {
                    blockTargetFeeRates.put(blockTarget, threeTierRates.minimumFee + (threeTierRates.hourFee > threeTierRates.minimumFee ? threeTierRates.hourFee * 0.2 : 0.0));
                } else {
                    blockTargetFeeRates.put(blockTarget, defaultblockTargetFeeRates.get(blockTarget));
                }

                if(lastRate != null) {
                    blockTargetFeeRates.put(blockTarget, Math.min(lastRate, blockTargetFeeRates.get(blockTarget)));
                }
                lastRate = blockTargetFeeRates.get(blockTarget);
            }

            if(threeTierRates.minimumFee != null) {
                blockTargetFeeRates.put(Integer.MAX_VALUE, threeTierRates.minimumFee);
            }
        } catch (Exception e) {
            if(log.isDebugEnabled()) {
                log.warn("Error retrieving recommended fee rates from " + url, e);
            } else {
                log.warn("Error retrieving recommended fee rates from " + url + " (" + e.getMessage() + ")");
            }
        }

        return blockTargetFeeRates;
    }

    protected ThreeTierRates getThreeTierRates(String url, HttpClientService httpClientService) throws Exception {
        return httpClientService.requestJson(url, ThreeTierRates.class, null);
    }

    @Override
    public String toString() {
        return name;
    }

    private record ThreeTierRates(Double fastestFee, Double halfHourFee, Double hourFee, Double minimumFee) {}
}
