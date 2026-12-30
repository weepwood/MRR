"""Additional line coverage floors for full builds, measured at abf40170."""

LINE_FLOORS = {
    "backend-unit": (16348, 23686),
    "backend-combined": (20864, 23686),
    "frontend": (17091, 30866),
}


def require_line_floor(scope: str, covered: int, total: int) -> None:
    minimum, denominator = LINE_FLOORS[scope]
    if total <= 0 or not 0 <= covered <= total:
        raise ValueError(f"{scope}: invalid line counts {covered}/{total}")
    # Avoid rounding percentages or trusting the percentage in the source report.
    if covered * denominator < minimum * total:
        raise ValueError(f"{scope}: line coverage {covered}/{total} below {minimum}/{denominator}")
