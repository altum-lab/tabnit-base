package com.altumlab.tabnit.pack;

import java.util.List;

/** 적재 요청의 한 쪽과 전체 수. */
public record PackLoadRequestPage(List<PackLoadRequest> requests, int total) {

    public PackLoadRequestPage {
        requests = List.copyOf(requests);
    }
}
