package com.altumlab.tabnit.connect;

import java.util.List;

/** 수집의 이력의 한 쪽과 전체 수. */
public record CollectionRunPage(List<CollectionRun> runs, int total) {

    public CollectionRunPage {
        runs = List.copyOf(runs);
    }
}
