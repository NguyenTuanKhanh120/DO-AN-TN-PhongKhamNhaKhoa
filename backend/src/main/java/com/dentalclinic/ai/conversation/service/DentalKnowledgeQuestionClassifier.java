package com.dentalclinic.ai.conversation.service;

import java.util.regex.Pattern;

final class DentalKnowledgeQuestionClassifier {

    private static final Pattern DENTAL_DOMAIN_PATTERN = Pattern.compile(
            "\\b(?:rang|nuou|loi|ham|mieng|nha khoa|cao rang|mang bam|men rang|nuoc bot|"
                    + "tuyen nuoc bot|sjogren|hiv|dai thao duong|herpes|ap to|vi giac|khuu giac|"
                    + "nghien rang|siet rang|khop ham|than kinh sinh ba|nha chu|fluoride|vi khuan)\\b"
    );
    private static final Pattern KNOWLEDGE_REQUEST_PATTERN = Pattern.compile(
            "\\b(?:giai thich|phan biet|so sanh|doi chieu|tai sao|vi sao|theo tai lieu|tai lieu|"
                    + "kho kien thuc|mo ta|noi gi|tim hieu|vai tro|co che|the nao|nhu vay khong|"
                    + "ra sao|co nhung|co phai|dung khong|dung chu|phai khong|bieu hien|dau hieu|"
                    + "hinh dang|dang nao|nguy co|anh huong gi|van de gi|tac dong|khac nhau|"
                    + "ung ho ket luan|nhan dinh|hay neu|neu nhung|dac diem)\\b"
    );
    private static final Pattern PERSONAL_DIAGNOSIS_PATTERN = Pattern.compile(
            "\\b(?:chan doan|xac suat|ke don|lieu (?:uong|dung)|"
                    + "toi (?:dang )?(?:mac|bi) benh gi|toi nen dieu tri)\\b"
    );
    private static final Pattern OPERATIONAL_REQUEST_PATTERN = Pattern.compile(
            "\\b(?:dich vu|bac si|dat lich|lich trong|trong lich|con lich|con ca|slot|bang gia|chi phi)\\b"
    );

    private DentalKnowledgeQuestionClassifier() {
    }

    static boolean matches(String normalizedMessage) {
        return DENTAL_DOMAIN_PATTERN.matcher(normalizedMessage).find()
                && KNOWLEDGE_REQUEST_PATTERN.matcher(normalizedMessage).find()
                && !OPERATIONAL_REQUEST_PATTERN.matcher(normalizedMessage).find()
                && !PERSONAL_DIAGNOSIS_PATTERN.matcher(normalizedMessage).find();
    }
}
