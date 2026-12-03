// @vitest-environment jsdom
import { cleanup, render, screen } from "@testing-library/react";
import userEvent from "@testing-library/user-event";
import { afterEach, describe, expect, it, vi } from "vitest";
import { DateField } from "./DateField.tsx";

afterEach(cleanup);

describe("DateField", () => {
  it("shows an ISO value in the Brazilian day-first order", () => {
    render(<DateField value="2026-01-09" onChange={() => {}} />);
    expect(screen.getByRole("textbox")).toHaveProperty("value", "09/01/2026");
  });

  it("emits the ISO day when a Brazilian date is typed", async () => {
    const onChange = vi.fn();
    const user = userEvent.setup();
    render(<DateField value="" onChange={onChange} />);
    await user.type(screen.getByRole("textbox"), "31/12/2026");
    expect(onChange).toHaveBeenLastCalledWith("2026-12-31");
  });

  it("accepts an ISO date typed in and emits it back", async () => {
    const onChange = vi.fn();
    const user = userEvent.setup();
    render(<DateField value="" onChange={onChange} />);
    await user.type(screen.getByRole("textbox"), "2026-12-31");
    expect(onChange).toHaveBeenLastCalledWith("2026-12-31");
  });

  it("does not emit while the typed text is not a real date", async () => {
    const onChange = vi.fn();
    const user = userEvent.setup();
    render(<DateField value="" onChange={onChange} />);
    await user.type(screen.getByRole("textbox"), "31/02/2026");
    expect(onChange).not.toHaveBeenCalled();
  });

  it("clears the day when the field is emptied", async () => {
    const onChange = vi.fn();
    const user = userEvent.setup();
    render(<DateField value="2026-12-31" onChange={onChange} />);
    await user.clear(screen.getByRole("textbox"));
    expect(onChange).toHaveBeenLastCalledWith("");
  });
});
