package electricity;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Calculates Time-of-Day (ToD) / Peak & Off-Peak electricity consumption,
 * simulated bills, surcharge/rebate breakdowns, and load-shifting savings recommendations.
 */
public class TodEstimator {

    // Default ToD tariff parameters based on standard smart-meter DISCOM structures
    public static final double DEFAULT_PEAK_SURCHARGE_PCT = 20.0; // +20% during Peak (18:00 - 22:00)
    public static final double DEFAULT_OFFPEAK_REBATE_PCT = 15.0; // -15% during Off-Peak (22:00 - 06:00)

    // Slot hour durations in a 24-hour cycle
    public static final double PEAK_HOURS = 4.0;      // 18:00 - 22:00 (4 hours)
    public static final double OFFPEAK_HOURS = 8.0;   // 22:00 - 06:00 (8 hours)
    public static final double NORMAL_HOURS = 12.0;   // 06:00 - 18:00 (12 hours)

    private final BillCalculator calculator;
    private double peakSurchargePct = DEFAULT_PEAK_SURCHARGE_PCT;
    private double offPeakRebatePct = DEFAULT_OFFPEAK_REBATE_PCT;

    public TodEstimator(BillCalculator calculator) {
        if (calculator == null) {
            throw new IllegalArgumentException("Bill calculator cannot be null.");
        }
        this.calculator = calculator;
    }

    public void setRates(double peakSurchargePct, double offPeakRebatePct) {
        if (peakSurchargePct < 0 || peakSurchargePct > 100) {
            throw new IllegalArgumentException("Peak surcharge must be between 0% and 100%.");
        }
        if (offPeakRebatePct < 0 || offPeakRebatePct > 100) {
            throw new IllegalArgumentException("Off-peak rebate must be between 0% and 100%.");
        }
        this.peakSurchargePct = peakSurchargePct;
        this.offPeakRebatePct = offPeakRebatePct;
    }

    public double getPeakSurchargePct() {
        return peakSurchargePct;
    }

    public double getOffPeakRebatePct() {
        return offPeakRebatePct;
    }

    /**
     * Represents the distribution of operating hours across ToD zones for an appliance.
     */
    public static class SlotHours {
        private final double peakHours;
        private final double normalHours;
        private final double offPeakHours;

        public SlotHours(double peakHours, double normalHours, double offPeakHours) {
            this.peakHours = Math.max(0, peakHours);
            this.normalHours = Math.max(0, normalHours);
            this.offPeakHours = Math.max(0, offPeakHours);
        }

        public double getPeakHours() { return peakHours; }
        public double getNormalHours() { return normalHours; }
        public double getOffPeakHours() { return offPeakHours; }
    }

    /**
     * Determines default realistic hour distributions for an appliance across
     * Peak (18-22h), Normal (06-18h), and Off-Peak (22-06h).
     */
    public static SlotHours getDefaultSlotHours(Appliance a) {
        double total = a.getHoursPerDay();
        String name = a.getName().toLowerCase(Locale.ROOT);

        double peak;
        double normal;
        double offPeak;

        if (name.contains("ac") || name.contains("air conditioner")) {
            // ACs typically run mostly during night sleep (off-peak) and evening (peak)
            peak = Math.min(total, 2.5);
            double remaining = total - peak;
            offPeak = Math.min(remaining, 6.0);
            normal = Math.max(0, remaining - offPeak);
        } else if (name.contains("geyser") || name.contains("water heater")) {
            // Geysers are predominantly used in the morning (normal daytime zone 6-9 AM)
            peak = Math.min(total, 0.2);
            normal = total - peak;
            offPeak = 0;
        } else if (name.contains("light") || name.contains("bulb") || name.contains("tube")) {
            // Lights run mostly during evening peak (18-22)
            peak = Math.min(total, 3.5);
            double rem = total - peak;
            normal = Math.min(rem, 2.0);
            offPeak = Math.max(0, rem - normal);
        } else if (name.contains("tv") || name.contains("television")) {
            // Television is heavily used during evening family prime time (peak)
            peak = Math.min(total, 2.5);
            double rem = total - peak;
            normal = Math.min(rem, 2.0);
            offPeak = Math.max(0, rem - normal);
        } else if (name.contains("washing") || name.contains("laundry")) {
            // Washing machines run 1-2 hours, often in morning or evening
            peak = Math.min(total, 0.5);
            normal = total - peak;
            offPeak = 0;
        } else if (name.contains("refrigerator") || name.contains("fridge")) {
            // Refrigerator compressor runs uniformly 24/7 across slots
            peak = total * (PEAK_HOURS / 24.0);
            normal = total * (NORMAL_HOURS / 24.0);
            offPeak = total * (OFFPEAK_HOURS / 24.0);
        } else if (name.contains("laptop") || name.contains("computer")) {
            // Laptops run mostly in working normal hours
            normal = Math.min(total, 6.0);
            double rem = total - normal;
            peak = Math.min(rem, 2.0);
            offPeak = Math.max(0, rem - peak);
        } else if (name.contains("fan")) {
            // Fans run day and night
            offPeak = total * 0.45;
            normal = total * 0.40;
            peak = total * 0.15;
        } else {
            // Generic proportional split
            peak = total * (PEAK_HOURS / 24.0);
            normal = total * (NORMAL_HOURS / 24.0);
            offPeak = total * (OFFPEAK_HOURS / 24.0);
        }

        return new SlotHours(peak, normal, offPeak);
    }

    public static class ApplianceTodResult {
        private final Appliance appliance;
        private final SlotHours slotHours;
        private final double peakUnits;
        private final double normalUnits;
        private final double offPeakUnits;
        private final double totalUnits;

        public ApplianceTodResult(Appliance appliance, SlotHours slotHours) {
            this.appliance = appliance;
            this.slotHours = slotHours;

            double factor = appliance.getQuantity() * Constants.DAYS_PER_MONTH / 1000.0;
            this.peakUnits = appliance.getWatts() * slotHours.getPeakHours() * factor;
            this.normalUnits = appliance.getWatts() * slotHours.getNormalHours() * factor;
            this.offPeakUnits = appliance.getWatts() * slotHours.getOffPeakHours() * factor;
            this.totalUnits = peakUnits + normalUnits + offPeakUnits;
        }

        public Appliance getAppliance() { return appliance; }
        public SlotHours getSlotHours() { return slotHours; }
        public double getPeakUnits() { return peakUnits; }
        public double getNormalUnits() { return normalUnits; }
        public double getOffPeakUnits() { return offPeakUnits; }
        public double getTotalUnits() { return totalUnits; }
    }

    public static class ShiftOpportunity {
        private final String applianceName;
        private final double shiftablePeakHours;
        private final double monthlyUnitsShifted;
        private final double monthlyRupeesSaved;
        private final double yearlyRupeesSaved;
        private final String recommendation;

        public ShiftOpportunity(String applianceName, double shiftablePeakHours,
                                double monthlyUnitsShifted, double monthlyRupeesSaved,
                                double yearlyRupeesSaved, String recommendation) {
            this.applianceName = applianceName;
            this.shiftablePeakHours = shiftablePeakHours;
            this.monthlyUnitsShifted = monthlyUnitsShifted;
            this.monthlyRupeesSaved = monthlyRupeesSaved;
            this.yearlyRupeesSaved = yearlyRupeesSaved;
            this.recommendation = recommendation;
        }

        public String getApplianceName() { return applianceName; }
        public double getShiftablePeakHours() { return shiftablePeakHours; }
        public double getMonthlyUnitsShifted() { return monthlyUnitsShifted; }
        public double getMonthlyRupeesSaved() { return monthlyRupeesSaved; }
        public double getYearlyRupeesSaved() { return yearlyRupeesSaved; }
        public String getRecommendation() { return recommendation; }
    }

    public static class TodSummary {
        private final double totalUnits;
        private final double peakUnits;
        private final double normalUnits;
        private final double offPeakUnits;

        private final double peakShare;
        private final double normalShare;
        private final double offPeakShare;

        private final double standardBill;
        private final double todBill;
        private final double peakSurchargeAmount;
        private final double offPeakDiscountAmount;
        private final double netDifference;

        private final double peakSurchargePct;
        private final double offPeakRebatePct;
        private final double averageRatePerUnit;

        private final List<ApplianceTodResult> applianceResults;
        private final List<ShiftOpportunity> shiftOpportunities;
        private final double potentialShiftSavings;

        public TodSummary(double totalUnits, double peakUnits, double normalUnits, double offPeakUnits,
                          double standardBill, double peakSurchargeAmount, double offPeakDiscountAmount,
                          double peakSurchargePct, double offPeakRebatePct, double averageRatePerUnit,
                          List<ApplianceTodResult> applianceResults,
                          List<ShiftOpportunity> shiftOpportunities,
                          double potentialShiftSavings) {
            this.totalUnits = totalUnits;
            this.peakUnits = peakUnits;
            this.normalUnits = normalUnits;
            this.offPeakUnits = offPeakUnits;

            this.peakShare = totalUnits > 0 ? (peakUnits / totalUnits * 100.0) : 0;
            this.normalShare = totalUnits > 0 ? (normalUnits / totalUnits * 100.0) : 0;
            this.offPeakShare = totalUnits > 0 ? (offPeakUnits / totalUnits * 100.0) : 0;

            this.standardBill = standardBill;
            this.peakSurchargeAmount = peakSurchargeAmount;
            this.offPeakDiscountAmount = offPeakDiscountAmount;
            this.todBill = standardBill + peakSurchargeAmount - offPeakDiscountAmount;
            this.netDifference = this.todBill - standardBill;

            this.peakSurchargePct = peakSurchargePct;
            this.offPeakRebatePct = offPeakRebatePct;
            this.averageRatePerUnit = averageRatePerUnit;

            this.applianceResults = applianceResults;
            this.shiftOpportunities = shiftOpportunities;
            this.potentialShiftSavings = potentialShiftSavings;
        }

        public double getTotalUnits() { return totalUnits; }
        public double getPeakUnits() { return peakUnits; }
        public double getNormalUnits() { return normalUnits; }
        public double getOffPeakUnits() { return offPeakUnits; }
        public double getPeakShare() { return peakShare; }
        public double getNormalShare() { return normalShare; }
        public double getOffPeakShare() { return offPeakShare; }
        public double getStandardBill() { return standardBill; }
        public double getTodBill() { return todBill; }
        public double getPeakSurchargeAmount() { return peakSurchargeAmount; }
        public double getOffPeakDiscountAmount() { return offPeakDiscountAmount; }
        public double getNetDifference() { return netDifference; }
        public double getPeakSurchargePct() { return peakSurchargePct; }
        public double getOffPeakRebatePct() { return offPeakRebatePct; }
        public double getAverageRatePerUnit() { return averageRatePerUnit; }
        public List<ApplianceTodResult> getApplianceResults() { return applianceResults; }
        public List<ShiftOpportunity> getShiftOpportunities() { return shiftOpportunities; }
        public double getPotentialShiftSavings() { return potentialShiftSavings; }
    }

    /**
     * Computes the complete ToD summary using default or custom slot distributions.
     */
    public TodSummary analyze(List<SlotHours> customSlots) {
        List<Appliance> appliances = calculator.getAppliances();
        List<ApplianceTodResult> appResults = new ArrayList<>();

        double sumPeakUnits = 0;
        double sumNormalUnits = 0;
        double sumOffPeakUnits = 0;

        for (int i = 0; i < appliances.size(); i++) {
            Appliance a = appliances.get(i);
            SlotHours sh;
            if (customSlots != null && i < customSlots.size() && customSlots.get(i) != null) {
                sh = customSlots.get(i);
            } else {
                sh = getDefaultSlotHours(a);
            }

            ApplianceTodResult res = new ApplianceTodResult(a, sh);
            appResults.add(res);

            sumPeakUnits += res.getPeakUnits();
            sumNormalUnits += res.getNormalUnits();
            sumOffPeakUnits += res.getOffPeakUnits();
        }

        double totalUnits = sumPeakUnits + sumNormalUnits + sumOffPeakUnits;
        double standardBill = calculator.totalBill();
        double fixedCharge = calculator.getTariff().getFixedCharge();
        double energyCharge = Math.max(0, standardBill - fixedCharge);
        double avgRate = totalUnits > 0 ? (energyCharge / totalUnits) : 0;

        double peakSurchargeAmount = sumPeakUnits * avgRate * (peakSurchargePct / 100.0);
        double offPeakDiscountAmount = sumOffPeakUnits * avgRate * (offPeakRebatePct / 100.0);

        // Find shift opportunities for appliances running in peak hours
        List<ShiftOpportunity> shiftList = new ArrayList<>();
        double totalPotentialSavings = 0;
        double shiftRateDiff = avgRate * ((peakSurchargePct + offPeakRebatePct) / 100.0);

        for (ApplianceTodResult ar : appResults) {
            Appliance a = ar.getAppliance();
            String name = a.getName().toLowerCase(Locale.ROOT);
            double peakH = ar.getSlotHours().getPeakHours();

            if (peakH > 0.05 && shiftRateDiff > 0) {
                boolean isHighlyShiftable = name.contains("washing") || name.contains("laundry")
                        || name.contains("geyser") || name.contains("water heater")
                        || name.contains("pump") || name.contains("motor")
                        || name.contains("ev") || name.contains("car")
                        || name.contains("scooter") || name.contains("dishwasher")
                        || name.contains("iron");

                double shiftableH = isHighlyShiftable ? peakH : (peakH * 0.5);
                double unitsShifted = (a.getWatts() * shiftableH * a.getQuantity() * Constants.DAYS_PER_MONTH) / 1000.0;
                double rupeesSaved = unitsShifted * shiftRateDiff;

                if (rupeesSaved >= 5.0) { // meaningful saving
                    String tip = isHighlyShiftable
                            ? String.format("Run %s during off-peak hours (after 10 PM or before 6 AM) instead of peak hours", a.getName())
                            : String.format("Reduce peak-hour usage of %s by %.1f hr/day", a.getName(), shiftableH);

                    shiftList.add(new ShiftOpportunity(
                            a.getName(),
                            shiftableH,
                            unitsShifted,
                            rupeesSaved,
                            rupeesSaved * 12.0,
                            tip
                    ));
                    totalPotentialSavings += rupeesSaved;
                }
            }
        }

        // Sort shift opportunities by highest monthly savings
        shiftList.sort((o1, o2) -> Double.compare(o2.getMonthlyRupeesSaved(), o1.getMonthlyRupeesSaved()));

        return new TodSummary(
                totalUnits,
                sumPeakUnits,
                sumNormalUnits,
                sumOffPeakUnits,
                standardBill,
                peakSurchargeAmount,
                offPeakDiscountAmount,
                peakSurchargePct,
                offPeakRebatePct,
                avgRate,
                appResults,
                shiftList,
                totalPotentialSavings
        );
    }
}

