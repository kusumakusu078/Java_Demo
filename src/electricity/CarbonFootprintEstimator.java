package electricity;

import java.util.ArrayList;
import java.util.List;

/**
 * Calculates carbon footprint (CO2 emissions) and Green Score based on electricity consumption.
 */
public class CarbonFootprintEstimator {

    // Standard Grid Emission Factors
    public static final double CO2_KG_PER_KWH = 0.82;        // Average grid power CO2 emission factor (kg/kWh)
    public static final double CO2_KG_PER_TREE_YEAR = 21.77;  // CO2 absorbed by one mature tree in a year
    public static final double CO2_KG_PER_CAR_KM = 0.12;      // CO2 emitted by an average petrol passenger car per km
    public static final double CO2_KG_PER_PHONE_CHARGE = 0.012; // CO2 for a full smartphone charge (~15 Wh)

    private final BillCalculator calculator;

    public CarbonFootprintEstimator(BillCalculator calculator) {
        if (calculator == null) {
            throw new IllegalArgumentException("Calculator cannot be null.");
        }
        this.calculator = calculator;
    }

    public static class ApplianceCarbonShare {
        private final String name;
        private final double monthlyKwh;
        private final double monthlyCo2Kg;
        private final double carbonSharePct;

        public ApplianceCarbonShare(String name, double monthlyKwh, double monthlyCo2Kg, double carbonSharePct) {
            this.name = name;
            this.monthlyKwh = monthlyKwh;
            this.monthlyCo2Kg = monthlyCo2Kg;
            this.carbonSharePct = carbonSharePct;
        }

        public String getName() { return name; }
        public double getMonthlyKwh() { return monthlyKwh; }
        public double getMonthlyCo2Kg() { return monthlyCo2Kg; }
        public double getCarbonSharePct() { return carbonSharePct; }
    }

    public static class CarbonSummary {
        private final double monthlyKwh;
        private final double annualKwh;
        private final double monthlyCo2Kg;
        private final double annualCo2Kg;
        private final double annualCo2Tonnes;

        private final int treesNeededAnnual;
        private final double carKmEquivalent;
        private final long phoneChargesEquivalent;

        private final int greenScore; // 0 - 100
        private final String grade;    // A+, A, B, C, D
        private final String ratingTitle;
        private final String ratingDescription;

        private final double potentialCo2SavedKgMonth;
        private final double potentialCo2SavedKgYear;
        private final int potentialTreesSaved;

        private final List<ApplianceCarbonShare> applianceShares;

        public CarbonSummary(double monthlyKwh, double annualKwh, double monthlyCo2Kg,
                             double annualCo2Kg, double annualCo2Tonnes,
                             int treesNeededAnnual, double carKmEquivalent, long phoneChargesEquivalent,
                             int greenScore, String grade, String ratingTitle, String ratingDescription,
                             double potentialCo2SavedKgMonth, double potentialCo2SavedKgYear,
                             int potentialTreesSaved, List<ApplianceCarbonShare> applianceShares) {
            this.monthlyKwh = monthlyKwh;
            this.annualKwh = annualKwh;
            this.monthlyCo2Kg = monthlyCo2Kg;
            this.annualCo2Kg = annualCo2Kg;
            this.annualCo2Tonnes = annualCo2Tonnes;
            this.treesNeededAnnual = treesNeededAnnual;
            this.carKmEquivalent = carKmEquivalent;
            this.phoneChargesEquivalent = phoneChargesEquivalent;
            this.greenScore = greenScore;
            this.grade = grade;
            this.ratingTitle = ratingTitle;
            this.ratingDescription = ratingDescription;
            this.potentialCo2SavedKgMonth = potentialCo2SavedKgMonth;
            this.potentialCo2SavedKgYear = potentialCo2SavedKgYear;
            this.potentialTreesSaved = potentialTreesSaved;
            this.applianceShares = applianceShares;
        }

        public double getMonthlyKwh() { return monthlyKwh; }
        public double getAnnualKwh() { return annualKwh; }
        public double getMonthlyCo2Kg() { return monthlyCo2Kg; }
        public double getAnnualCo2Kg() { return annualCo2Kg; }
        public double getAnnualCo2Tonnes() { return annualCo2Tonnes; }
        public int getTreesNeededAnnual() { return treesNeededAnnual; }
        public double getCarKmEquivalent() { return carKmEquivalent; }
        public long getPhoneChargesEquivalent() { return phoneChargesEquivalent; }
        public int getGreenScore() { return greenScore; }
        public String getGrade() { return grade; }
        public String getRatingTitle() { return ratingTitle; }
        public String getRatingDescription() { return ratingDescription; }
        public double getPotentialCo2SavedKgMonth() { return potentialCo2SavedKgMonth; }
        public double getPotentialCo2SavedKgYear() { return potentialCo2SavedKgYear; }
        public int getPotentialTreesSaved() { return potentialTreesSaved; }
        public List<ApplianceCarbonShare> getApplianceShares() { return applianceShares; }
    }

    public CarbonSummary calculate() {
        double monthlyKwh = calculator.totalUnits();
        double annualKwh = monthlyKwh * 12.0;

        double monthlyCo2Kg = monthlyKwh * CO2_KG_PER_KWH;
        double annualCo2Kg = annualKwh * CO2_KG_PER_KWH;
        double annualCo2Tonnes = annualCo2Kg / 1000.0;

        int treesNeeded = (int) Math.ceil(annualCo2Kg / CO2_KG_PER_TREE_YEAR);
        double carKm = monthlyCo2Kg / CO2_KG_PER_CAR_KM;
        long phoneCharges = Math.round(monthlyCo2Kg / CO2_KG_PER_PHONE_CHARGE);

        // Calculate Green Score (0-100) & Grade
        int score;
        String grade;
        String title;
        String desc;

        if (monthlyKwh <= 0.1) {
            score = 100;
            grade = "A+";
            title = "Zero Emission";
            desc = "No power consumed yet. Pristine ecological footprint.";
        } else if (monthlyKwh <= 100) {
            score = (int) Math.round(90 + (100 - monthlyKwh) / 10.0);
            grade = "A+";
            title = "Eco Champion 🌟";
            desc = "Extremely low power usage! Your household has a minimal carbon footprint.";
        } else if (monthlyKwh <= 200) {
            score = (int) Math.round(75 + (200 - monthlyKwh) / 100.0 * 14.0);
            grade = "A";
            title = "Energy Efficient 🌱";
            desc = "Well-balanced electricity consumption. Well below national urban average.";
        } else if (monthlyKwh <= 350) {
            score = (int) Math.round(55 + (350 - monthlyKwh) / 150.0 * 19.0);
            grade = "B";
            title = "Moderate Footprint ⚡";
            desc = "Standard household consumption. Room for energy-saving improvements.";
        } else if (monthlyKwh <= 500) {
            score = (int) Math.round(35 + (500 - monthlyKwh) / 150.0 * 19.0);
            grade = "C";
            title = "High Consumption ⚠️";
            desc = "High carbon output. Consider adopting BLDC fans, LED lighting, or solar power.";
        } else {
            score = Math.max(10, (int) Math.round(35 - (monthlyKwh - 500) / 500.0 * 25.0));
            grade = "D";
            title = "Carbon Heavy 🔥";
            desc = "Heavy emissions profile. Significant opportunity to save money and the environment.";
        }

        // Appliance-wise carbon contributions
        List<ApplianceCarbonShare> shares = new ArrayList<>();
        for (Appliance a : calculator.getAppliances()) {
            double aKwh = a.monthlyKwh();
            double aCo2 = aKwh * CO2_KG_PER_KWH;
            double sharePct = monthlyKwh > 0 ? (aKwh / monthlyKwh * 100.0) : 0;
            shares.add(new ApplianceCarbonShare(a.getName(), aKwh, aCo2, sharePct));
        }
        shares.sort((s1, s2) -> Double.compare(s2.getMonthlyCo2Kg(), s1.getMonthlyCo2Kg()));

        // Potential CO2 savings from suggestions
        SavingsAnalyzer analyzer = new SavingsAnalyzer(calculator);
        List<Suggestion> tips = analyzer.suggestions();
        double savedUnits = 0;
        for (Suggestion s : tips) {
            savedUnits += s.getUnitsSaved();
        }
        double potentialCo2SavedMonth = savedUnits * CO2_KG_PER_KWH;
        double potentialCo2SavedYear = potentialCo2SavedMonth * 12.0;
        int potentialTrees = (int) Math.ceil(potentialCo2SavedYear / CO2_KG_PER_TREE_YEAR);

        return new CarbonSummary(
            monthlyKwh, annualKwh, monthlyCo2Kg, annualCo2Kg, annualCo2Tonnes,
            treesNeeded, carKm, phoneCharges,
            score, grade, title, desc,
            potentialCo2SavedMonth, potentialCo2SavedYear, potentialTrees,
            shares
        );
    }
}

