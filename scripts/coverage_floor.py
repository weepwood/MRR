"""Additional line coverage floors for full builds, based on acfbe9d9 and the 90% / 60% goals."""

LINE_FLOORS = {
    "backend-unit": (16571, 23686),
    "backend-combined": (21318, 23686),
    "frontend": (18520, 30866),
}


def require_line_floor(scope: str, covered: int, total: int) -> None:
    minimum, denominator = LINE_FLOORS[scope]
    if total <= 0 or not 0 <= covered <= total:
        raise ValueError(f"{scope}: invalid line counts {covered}/{total}")
    # Avoid rounding percentages or trusting the percentage in the source report.
    if covered * denominator < minimum * total:
        raise ValueError(f"{scope}: line coverage {covered}/{total} below {minimum}/{denominator}")
