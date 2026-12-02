package com.buyology.ecommerce.partnership;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class PartnershipApplicationTest {
    private final Validator validator=Validation.buildDefaultValidatorFactory().getValidator();
    static PartnershipApplication application(Map<String,Boolean> answers, List<String> partnerships, String investment, String website, String trap) {
        return application(answers,partnerships,investment,website,trap,null);
    }
    static PartnershipApplication application(Map<String,Boolean> answers, List<String> partnerships, String investment, String website, String trap, String market) {
        return new PartnershipApplication(UUID.randomUUID(),"Partner Name","Partner Company","Baku / Azerbaijan","+994 50 123 4567","partner@example.com",website,answers,investment,partnerships,"Buyology offers the products and partnership support our business needs.",trap,market);
    }
    static Map<String,Boolean> answers() { Map<String,Boolean> result=new HashMap<>(); PartnershipApplication.ANSWER_KEYS.forEach(k->result.put(k,false)); return result; }
    static PartnershipApplication valid() { return application(answers(),List.of("STOCKIST"),"USD 50,000–75,000",null,""); }
    @Test void allNoAnswersAndOptionalWebsiteAreValid() { assertTrue(validator.validate(valid()).isEmpty()); }
    @Test void missingFinalConfirmationIsRejected() { Map<String,Boolean> a=answers(); a.remove("finalDiscussion"); assertFalse(validator.validate(application(a,List.of("STOCKIST"),"USD 50,000–75,000",null,"")).isEmpty()); }
    @Test void nullAnswerCannotBeMistakenForNo() { Map<String,Boolean> a=answers(); a.put("storage",null); assertFalse(validator.validate(application(a,List.of("STOCKIST"),"USD 50,000–75,000",null,"")).isEmpty()); }
    @Test void unknownQuestionCannotReplaceRequiredQuestion() { Map<String,Boolean> a=answers(); a.remove("team"); a.put("unknown",true); assertFalse(validator.validate(application(a,List.of("STOCKIST"),"USD 50,000–75,000",null,"")).isEmpty()); }
    @Test void partnershipSelectionRequired() { assertFalse(validator.validate(application(answers(),List.of(),"USD 50,000–75,000",null,"")).isEmpty()); }
    @Test void multiplePartnershipInterestsRejected() { assertFalse(validator.validate(application(answers(),List.of("STOCKIST_RETAILER","FUTURE_TERRITORY"),"Investment available subject to final business plan","@company","")).isEmpty()); }
    @Test void unknownAndDuplicatePartnershipsRejected() { for(List<String> choices:List.of(List.of("UNKNOWN"),List.of("STOCKIST","STOCKIST"))) assertFalse(validator.validate(application(answers(),choices,"USD 50,000–75,000",null,"")).isEmpty()); }
    @Test void invalidInvestmentRejected() { assertFalse(validator.validate(application(answers(),List.of("STOCKIST"),"USD 1",null,"")).isEmpty()); }
    // A filled honeypot is no longer a validation error, which told the bot what to fix. The controller drops it instead.
    @Test void filledHoneypotPassesValidationButIsFlagged() {
        PartnershipApplication bot=application(answers(),List.of("STOCKIST"),"USD 50,000–75,000",null,"spam");
        assertTrue(validator.validate(bot).isEmpty()); assertTrue(bot.isHoneypotFilled()); assertFalse(valid().isHoneypotFilled());
    }
    @Test void allBasicContactFieldsRequired() { PartnershipApplication a=valid(); assertFalse(validator.validate(new PartnershipApplication(a.requestId(),"","","","","",null,a.answers(),a.investment(),a.partnerships(),a.whyBuyology(),"",null)).isEmpty()); }
    @Test void reasonIsRequiredAndBounded() {
        PartnershipApplication a=valid();
        for (String reason : Arrays.asList(null,"","   ","x".repeat(2001))) {
            PartnershipApplication invalid=new PartnershipApplication(a.requestId(),a.name(),a.company(),a.cityCountry(),a.phone(),a.email(),a.website(),a.answers(),a.investment(),a.partnerships(),reason,"",null);
            assertTrue(validator.validate(invalid).stream().anyMatch(v->v.getPropertyPath().toString().equals("whyBuyology")));
        }
    }
    static Map<String,Boolean> indiaAnswers() { Map<String,Boolean> result=new HashMap<>(); PartnershipApplication.ANSWER_KEYS_IN.forEach(k->result.put(k,true)); return result; }
    static PartnershipApplication india() { return application(indiaAnswers(),List.of("RESELLER"),"₹3–5 lakh",null,"","IN"); }
    @Test void indiaSiteUsesRupeeRangesOnly() {
        assertTrue(validator.validate(india()).isEmpty());
        for (String range : PartnershipApplication.INVESTMENTS_INR) assertTrue(validator.validate(application(indiaAnswers(),List.of("STOCKIST"),range,null,"","IN")).isEmpty(), range);
        assertFalse(validator.validate(application(indiaAnswers(),List.of("STOCKIST"),"USD 50,000–75,000",null,"","IN")).isEmpty());
        assertFalse(validator.validate(application(indiaAnswers(),List.of("STOCKIST"),"₹50–75 lakh",null,"","IN")).isEmpty(), "the first rupee bands are retired");
        assertFalse(validator.validate(application(answers(),List.of("STOCKIST"),"₹3–5 lakh",null,"")).isEmpty());
        assertFalse(validator.validate(application(answers(),List.of("STOCKIST"),"USD 50,000–75,000",null,"","AE")).isEmpty());
    }
    @Test void eachSiteRequiresItsOwnQuestions() {
        assertFalse(validator.validate(application(answers(),List.of("STOCKIST"),"₹3–5 lakh",null,"","IN")).isEmpty(), "India asks no monthly sales targets");
        assertFalse(validator.validate(application(indiaAnswers(),List.of("STOCKIST"),"USD 50,000–75,000",null,"")).isEmpty(), "the main site still asks them");
        Map<String,Boolean> missing=indiaAnswers(); missing.remove("localNetworking"); missing.put("growthSales",true);
        assertFalse(validator.validate(application(missing,List.of("STOCKIST"),"₹3–5 lakh",null,"","IN")).isEmpty());
    }
    @Test void resellerIsAnIndiaPartnershipOnly() {
        assertTrue(validator.validate(india()).isEmpty());
        assertFalse(validator.validate(application(answers(),List.of("RESELLER"),"USD 50,000–75,000",null,"")).isEmpty());
        for (String partnership : PartnershipApplication.PARTNERSHIPS) assertTrue(validator.validate(application(indiaAnswers(),List.of(partnership),"₹5–10 lakh",null,"","IN")).isEmpty(), partnership);
    }
    @Test void storedRequestsFromBeforeTheMarketFieldStillRead() throws Exception {
        ObjectMapper mapper=new ObjectMapper(); PartnershipApplication a=valid();
        String legacy=mapper.writeValueAsString(a).replace(",\"market\":null","");
        assertFalse(legacy.contains("market"));
        assertEquals(a,mapper.readValue(legacy,PartnershipApplication.class));
    }
    @Test void payloadRoundTripsWithoutComputedValidationFields() throws Exception { ObjectMapper mapper=new ObjectMapper(); PartnershipApplication a=valid(); String json=mapper.writeValueAsString(a); assertFalse(json.contains("answersComplete")); assertEquals(a,mapper.readValue(json,PartnershipApplication.class)); }
}
