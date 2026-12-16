import { apiClient, unwrap } from "@/services/api/client";
import type { ApiResponse, PageResponse } from "@/types/api";

export interface PatientNotification {
  id: string;
  appointmentId: string;
  title: string;
  content: string;
  createdAt: string;
  readAt: string | null;
}

export const getNotifications = async (page: number): Promise<PageResponse<PatientNotification>> => unwrap((await apiClient.get<ApiResponse<PageResponse<PatientNotification>>>("/api/patient/notifications", { params: { page, size: 20 } })).data);
export const getUnreadNotificationCount = async (): Promise<number> => unwrap((await apiClient.get<ApiResponse<number>>("/api/patient/notifications/unread-count")).data);
export const markNotificationRead = async (id: string): Promise<void> => { await apiClient.patch(`/api/patient/notifications/${id}/read`); };
