package com.jianofreo.job.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** The admin's on/off switches. One row, and no row at all until something is changed: everything is on then. */
@Data
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "site_settings")
public class SiteSettings {

    public static final int ID = 1;

    @Id
    private Integer id;

    private boolean videosOn;
    private boolean signupsOn;
    private boolean paymentsOn;

    /** Shown to people instead of the standard text when something is off. Null = use the standard text. */
    @Column(length = 300)
    private String message;

    /** The developer API (/v1). Null = never changed: on. */
    private Boolean apiOn;

    /** Seconds of video a day a Pro account can send through the API. Null = never changed. */
    private Integer apiDailySeconds;

    /** Seconds of video a day for all guests and free accounts together. Null = never changed. */
    private Integer freeDailySeconds;

    /** Above this many GB of videos the oldest files are removed. 0 = never. Null = never changed. */
    private Integer storageLimitGb;

    public SiteSettings(Integer id, boolean videosOn, boolean signupsOn, boolean paymentsOn, String message) {
        this(id, videosOn, signupsOn, paymentsOn, message, null, null, null, null);
    }
}
