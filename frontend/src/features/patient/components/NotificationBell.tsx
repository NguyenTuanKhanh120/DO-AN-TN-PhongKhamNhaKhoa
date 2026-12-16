import { Bell, X } from "lucide-react";
import { Link } from "react-router-dom";
import { useNotificationPreview, useUnreadNotificationCount } from "../hooks/useNotifications";

export function NotificationBell() {
  const query = useUnreadNotificationCount();
  const count = query.data ?? 0;
  const { previewVisible, dismissPreview } = useNotificationPreview(query.data);

  return <div className="relative ml-auto mr-4">
    <Link to="/patient/notifications" onClick={dismissPreview} className="relative block rounded-lg p-2 text-slate-600 hover:bg-slate-100" aria-label={query.isError ? "Thông báo — chưa tải được số chưa đọc" : `Thông báo, ${count} chưa đọc`}>
      <Bell className="h-5 w-5" />
      {count > 0 && !previewVisible && <span className="absolute -right-1 -top-1 rounded-full bg-red-600 px-1.5 text-xs font-bold text-white">{count > 99 ? "99+" : count}</span>}
    </Link>
    {previewVisible && <div role="status" className="fixed left-4 right-4 top-20 z-30 rounded-xl border border-amber-200 bg-amber-50 p-4 text-amber-950 shadow-lg sm:absolute sm:left-auto sm:right-0 sm:top-12 sm:w-96">
      <div className="flex items-start gap-3">
        <Bell className="mt-0.5 h-5 w-5 shrink-0 text-amber-700" />
        <div className="min-w-0 flex-1">
          <p className="font-bold">Thông báo bác sĩ vắng lịch khám</p>
          <p className="mt-1 text-sm leading-relaxed">Bạn có {count} thông báo chưa đọc về bác sĩ vắng liên quan đến lịch khám. Nhấn chuông để xem chi tiết.</p>
        </div>
        <button type="button" onClick={dismissPreview} className="rounded-lg p-1 text-amber-700 hover:bg-amber-100" aria-label="Đóng lời nhắc thông báo"><X className="h-4 w-4" /></button>
      </div>
    </div>}
  </div>;
}
