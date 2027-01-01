package cn.jian.ecosystem.browser;

import android.os.Bundle;

interface IBrowserBridge {
    Bundle getCapabilities();
    Bundle readPage(String grant);
    Bundle getSnapshot(String session);
    Bundle scroll(String session, int deltaY);
    Bundle prepareClick(String session, String snapshot, String target);
    Bundle revoke(String session);
    Bundle openBackground(String url);
    Bundle offerExistingTabs(boolean control);
    Bundle grantExistingTab(String offer, int index);
    Bundle describeClick(String grant);
    Bundle finishClick(String grant, boolean approved);
    Bundle readAutomation(String session, in Bundle options);
    Bundle prepareAction(String session, String snapshot, String target, in Bundle action);
    Bundle describeAction(String grant);
    Bundle finishAction(String grant, boolean approved);
    Bundle openBackgroundInSpace(String url, String space);
    Bundle openAuthorizedBackground(String url, String approvedOrigin);
    Bundle openView(String url);
    Bundle attachView(String session, in Bundle host);
    Bundle resizeView(String session, int width, int height);
    Bundle detachView(String session);
    Bundle controlView(String session, String action, String url);
}
