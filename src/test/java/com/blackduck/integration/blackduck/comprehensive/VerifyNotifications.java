package com.blackduck.integration.blackduck.comprehensive;

import com.blackduck.integration.blackduck.api.generated.view.UserView;
import com.blackduck.integration.blackduck.api.manual.component.VersionBomCodeLocationBomComputedNotificationContent;
import com.blackduck.integration.blackduck.api.manual.temporary.enumeration.NotificationType;
import com.blackduck.integration.blackduck.api.manual.view.NotificationUserView;
import com.blackduck.integration.blackduck.api.manual.view.NotificationView;
import com.blackduck.integration.blackduck.api.manual.view.VersionBomCodeLocationBomComputedNotificationUserView;
import com.blackduck.integration.blackduck.api.manual.view.VersionBomCodeLocationBomComputedNotificationView;
import com.blackduck.integration.blackduck.service.dataservice.BlackDuckRegistrationService;
import com.blackduck.integration.blackduck.service.dataservice.NotificationService;
import com.blackduck.integration.blackduck.service.request.NotificationEditor;
import com.blackduck.integration.exception.IntegrationException;
import com.blackduck.integration.rest.HttpUrl;

import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

public class VerifyNotifications {
    // Notifications are generated asynchronously, and the per-user notifications can lag behind the system-wide ones, so poll rather than assuming they exist already.
    private static final long NOTIFICATION_TIMEOUT_MS = 3 * 60 * 1000L;
    private static final long NOTIFICATION_POLL_INTERVAL_MS = 5 * 1000L;

    /**
     * @param projectVersionUrl the project version the calling test created. The BOM computed notifications are restricted to this project version so that
     *                          notifications produced by other tests (or anything else using the same server) in the query window can't affect the result.
     */
    public static void verify(UserView currentUser, BlackDuckRegistrationService blackDuckRegistrationService, NotificationService notificationService, Date userStartDate, Date systemStartDate, HttpUrl projectVersionUrl)
        throws IntegrationException, InterruptedException {
        Date endDate = Date.from(new Date().toInstant().plus(7, ChronoUnit.DAYS));

        NotificationEditor systemDateEditor = new NotificationEditor(systemStartDate, endDate);
        NotificationEditor userDateEditor = new NotificationEditor(userStartDate, endDate);

        List<String> bomComputedFilter = Arrays.asList(NotificationType.VERSION_BOM_CODE_LOCATION_BOM_COMPUTED.name());
        NotificationEditor systemDateFilteredEditor = new NotificationEditor(systemStartDate, endDate, bomComputedFilter);
        NotificationEditor userDateFilteredEditor = new NotificationEditor(userStartDate, endDate, bomComputedFilter);

        // These are declared outside the loop so the results from the final attempt are available to the assertions after it.
        List<NotificationView> allNotifications;
        List<NotificationUserView> allUserNotifications;
        List<VersionBomCodeLocationBomComputedNotificationView> bomComputedNotifications;
        List<VersionBomCodeLocationBomComputedNotificationUserView> bomComputedUserNotifications;

        // Poll: Black Duck creates notifications asynchronously, so they may not exist yet right after the upload finishes.
        // Each pass re-fetches everything, and we stop as soon as the data looks complete or we run out of time.
        long deadline = System.currentTimeMillis() + NOTIFICATION_TIMEOUT_MS;
        while (true) {
            // Unfiltered lists (all notification types): the system-wide list, and the list for the current user.
            allNotifications = notificationService.getAllNotifications(systemDateEditor);
            allUserNotifications = notificationService.getAllUserNotifications(currentUser, userDateEditor);

            // The same two lists, restricted to BOM-computed notifications only.
            List<NotificationView> filteredNotifications = notificationService.getAllNotifications(systemDateFilteredEditor);
            List<NotificationUserView> filteredUserNotifications = notificationService.getAllUserNotifications(currentUser, userDateFilteredEditor);

            // Keep only the BOM-computed notifications for the project version this test created, and drop everything else.
            // Otherwise a notification from another test (or another job on the same server) that happens to fall inside the
            // time window would show up in one list but not the other, and the comparison at the end would fail.
            bomComputedNotifications =
                filteredNotifications
                    .stream()
                    .map(notificationView -> (VersionBomCodeLocationBomComputedNotificationView) notificationView)
                    .filter(notificationView -> isForProjectVersion(notificationView, projectVersionUrl))
                    .collect(Collectors.toList());

            bomComputedUserNotifications =
                filteredUserNotifications
                    .stream()
                    .map(notificationView -> (VersionBomCodeLocationBomComputedNotificationUserView) notificationView)
                    .filter(notificationView -> isForProjectVersion(notificationView, projectVersionUrl))
                    .collect(Collectors.toList());

            // "Done" means: every list has something in it, AND the system and user lists contain the same BOM-computed notifications.
            // The user list can lag behind the system list, so the lists may disagree for a while even though the notification exists.
            boolean notificationsArrived = !allNotifications.isEmpty()
                                               && !allUserNotifications.isEmpty()
                                               && !bomComputedNotifications.isEmpty()
                                               && !bomComputedUserNotifications.isEmpty();
            boolean systemAndUserAgree = getContents(bomComputedNotifications).equals(getContents(bomComputedUserNotifications));
            if ((notificationsArrived && systemAndUserAgree) || System.currentTimeMillis() >= deadline) {
                // Either everything arrived, or we timed out. We deliberately don't throw on timeout: the assertions below
                // fail with a clear message showing exactly which list was empty or which lists didn't match.
                break;
            }
            // Not ready yet: wait a bit, then fetch again.
            Thread.sleep(NOTIFICATION_POLL_INTERVAL_MS);
        }

        // Everything below checks the final results from the polling loop above.
        assertFalse(allNotifications.isEmpty());
        assertFalse(allUserNotifications.isEmpty());

        assertFalse(bomComputedNotifications.isEmpty());
        assertFalse(bomComputedUserNotifications.isEmpty());

        // ejk - BD has a known bug in 2020.10.0 where version bom computed is
        // NOT included when asking for all
        /*
         * ejk 2021-07-16
         * TODO should this be in VersionSupport?
         */
        String version = blackDuckRegistrationService.getBlackDuckServerData().getVersion();
        if (!"2020.10.0".equals(version)) {
            assertTrue(allNotifications.containsAll(bomComputedNotifications));
            assertTrue(allUserNotifications.containsAll(bomComputedUserNotifications));
        }
        assertEquals(getContents(bomComputedNotifications), getContents(bomComputedUserNotifications));
    }

    private static boolean isForProjectVersion(NotificationView<VersionBomCodeLocationBomComputedNotificationContent> notification, HttpUrl projectVersionUrl) {
        return projectVersionUrl.string().equals(notification.getContent().getProjectVersion());
    }

    private static boolean isForProjectVersion(NotificationUserView<VersionBomCodeLocationBomComputedNotificationContent> notification, HttpUrl projectVersionUrl) {
        return projectVersionUrl.string().equals(notification.getContent().getProjectVersion());
    }

    private static List<VersionBomCodeLocationBomComputedNotificationContent> getContents(List<? extends NotificationView<VersionBomCodeLocationBomComputedNotificationContent>> notifications) {
        return notifications
                   .stream()
                   .map(NotificationView::getContent)
                   .collect(Collectors.toList());
    }

}
