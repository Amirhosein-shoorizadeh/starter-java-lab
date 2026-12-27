package edu.softwarelab.starter.validation;

/** شبای ایران (GEN-13): IR و ۲۴ رقم با رقم کنترل درست (ISO 13616، mod 97). */
public final class Iban {

    public static boolean isValid(String iban) {
        if (iban == null || !iban.matches("IR[0-9]{24}")) return false;
        // IR → 1827 و دو رقم کنترل به انتها می‌رود
        String rearranged = iban.substring(4) + "1827" + iban.substring(2, 4);
        int remainder = 0;
        for (int i = 0; i < rearranged.length(); i++) {
            remainder = (remainder * 10 + (rearranged.charAt(i) - '0')) % 97;
        }
        return remainder == 1;
    }

    private Iban() { }
}
