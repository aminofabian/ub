package zelisline.ub.desktop.api.dto;

import java.util.List;

/**
 * Cloud → till: shifts changed online since a time, with their drawouts
 * (sales travel through the sales pull). Each till skips its own shifts.
 */
public record CloudShiftsSnapshot(List<ShiftSyncRequest.ShiftData> shifts) {}
