package com.example.chagok.admin.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.example.chagok.admin.service.WookLiveAnalysisService.WookLivePlateItem;
import com.example.chagok.admin.service.WookLiveAnalysisService.WookLivePlateQueue;

class WookLivePlateQueueTest {

    @Test
    void ordersByEntryOrderPreservesOcrErrorsAndDuplicatePlateStringsAndHandlesQueueEmpty() {
        WookLivePlateQueue queue = new WookLivePlateQueue(10);

        // entry_order가 뒤섞여 도착해도 seal 시점에 entry_order 오름차순으로 정렬된다.
        assertThat(queue.canAdd()).isTrue();
        queue.addCandidate("det:det-2", "det-2", 2, "12가3456", "OK");
        queue.addCandidate("det:det-1", "det-1", 1, null, "OCR_ERROR");
        // 동일 번호판 문자열의 재통과도 별도 항목으로 유지한다.
        queue.addCandidate("det:det-3", "det-3", 3, "12가3456", "OK");
        // 연속 OCR 실패도 null 기준으로 병합하지 않고 별도 항목으로 유지한다.
        queue.addCandidate("det:det-4", "det-4", 4, null, "OCR_ERROR");

        // 동일 detection_id 중복은 중복으로 판별된다.
        assertThat(queue.isDuplicate("det:det-2")).isTrue();
        assertThat(queue.isDuplicate("det:det-new")).isFalse();

        queue.sealByEntryOrder();
        assertThat(queue.totalCount()).isEqualTo(4);
        assertThat(queue.consumedCount()).isEqualTo(0);

        WookLivePlateItem c1 = queue.pollNext();
        assertThat(c1).isNotNull();
        assertThat(c1.detectionId()).isEqualTo("det-1");
        assertThat(c1.plate()).isNull();
        assertThat(c1.ocrStatus()).isEqualTo("OCR_ERROR");
        assertThat(queue.consumedCount()).isEqualTo(1);

        WookLivePlateItem c2 = queue.pollNext();
        assertThat(c2).isNotNull();
        assertThat(c2.detectionId()).isEqualTo("det-2");
        assertThat(c2.plate()).isEqualTo("12가3456");
        assertThat(c2.ocrStatus()).isEqualTo("OK");
        assertThat(queue.consumedCount()).isEqualTo(2);

        WookLivePlateItem c3 = queue.pollNext();
        assertThat(c3).isNotNull();
        assertThat(c3.detectionId()).isEqualTo("det-3");
        assertThat(c3.plate()).isEqualTo("12가3456");
        assertThat(queue.consumedCount()).isEqualTo(3);

        WookLivePlateItem c4 = queue.pollNext();
        assertThat(c4).isNotNull();
        assertThat(c4.detectionId()).isEqualTo("det-4");
        assertThat(c4.plate()).isNull();
        assertThat(c4.ocrStatus()).isEqualTo("OCR_ERROR");
        assertThat(queue.consumedCount()).isEqualTo(4);

        // 큐 부족 시 null 반환, consumedCount는 더 이상 증가하지 않는다.
        assertThat(queue.pollNext()).isNull();
        assertThat(queue.totalCount()).isEqualTo(4);
        assertThat(queue.consumedCount()).isEqualTo(4);
    }

    @Test
    void enforcesMaxCapacityLimit() {
        WookLivePlateQueue queue = new WookLivePlateQueue(2);
        assertThat(queue.canAdd()).isTrue();
        queue.addCandidate("det:det-1", "det-1", 1, "11가1111", "OK");
        assertThat(queue.canAdd()).isTrue();
        queue.addCandidate("det:det-2", "det-2", 2, "22나2222", "OK");
        assertThat(queue.canAdd()).isFalse();
    }
}
