import { AlertTriangle } from "lucide-react";

export function AppointmentAbsenceWarning({ message }: { message?: string | null }) {
  if (!message) return null;
  return <div role="note" className="mt-3 flex items-start gap-2 rounded-xl bg-amber-50 p-3 text-sm font-normal text-amber-900"><AlertTriangle className="mt-0.5 h-4 w-4 shrink-0" /><p>{message}</p></div>;
}
