import { ChevronLeft, ChevronRight } from "lucide-react";
import { Button } from "./Button";

export function Pagination({ page, totalPages, totalElements, onPageChange, showNumbers = false }: {
  page: number;
  totalPages: number;
  totalElements: number;
  onPageChange: (page: number) => void;
  showNumbers?: boolean;
}) {
  if (totalPages <= 1) return <p className="text-sm text-muted">{totalElements} kết quả</p>;
  const visiblePages = [...new Set([0, page - 1, page, page + 1, totalPages - 1])]
    .filter((index) => index >= 0 && index < totalPages)
    .sort((left, right) => left - right);
  return (
    <div className={showNumbers ? "flex flex-col items-center gap-3" : "flex flex-wrap items-center justify-between gap-3"}>
      <p className="text-sm text-muted">Trang {page + 1}/{totalPages} · {totalElements} kết quả</p>
      <div className="flex flex-wrap items-center justify-center gap-2">
        <Button variant="outline" size="sm" disabled={page === 0} onClick={() => onPageChange(page - 1)} aria-label="Trang trước">
          <ChevronLeft className="h-4 w-4" /> Trước
        </Button>
        {showNumbers && visiblePages.map((index, position) => (
          <span key={index} className="inline-flex items-center gap-2">
            {position > 0 && index - (visiblePages[position - 1] ?? index) > 1 && (
              <span className="px-1 text-muted" aria-hidden="true">…</span>
            )}
            <Button
              variant={index === page ? "primary" : "outline"}
              size="sm"
              className="min-w-9"
              aria-label={`Trang ${index + 1}`}
              aria-current={index === page ? "page" : undefined}
              onClick={() => onPageChange(index)}
            >
              {index + 1}
            </Button>
          </span>
        ))}
        <Button variant="outline" size="sm" disabled={page >= totalPages - 1} onClick={() => onPageChange(page + 1)} aria-label="Trang sau">
          Sau <ChevronRight className="h-4 w-4" />
        </Button>
      </div>
    </div>
  );
}
