package engine.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.jogamp.newt.event.KeyEvent;

import engine.input.InputState;
import engine.render.UiCanvas;
import engine.render.UiFont;

class GuiTest {
  /** Every character is 8 px wide, lines are 16 px; records what was drawn. */
  static final class FakeCanvas implements UiCanvas {
    final List<float[]> rects = new ArrayList<>();
    final List<String> texts = new ArrayList<>();
    int clips;

    @Override
    public void pushClip(float x, float y, float w, float h) {
      this.clips++;
    }

    @Override
    public void drawRect(float x, float y, float w, float h, float r, float g, float b, float a) {
      this.rects.add(new float[] { x, y, w, h });
    }

    @Override
    public void drawText(UiFont font, String text, float x, float y, float scale, float r, float g, float b,
        float a) {
      this.texts.add(text);
    }

    @Override
    public float textWidth(UiFont font, String text, float scale) {
      return text.codePointCount(0, text.length()) * 8f * scale;
    }

    @Override
    public float lineHeight(UiFont font, float scale) {
      return 16f * scale;
    }
  }

  private final InputState input = new InputState();
  private final Clipboard clipboard = Clipboard.inMemory();
  private final Gui gui = new Gui(this.input, this.clipboard);
  private FakeCanvas canvas = new FakeCanvas();

  // the panel is at 10,10, 200 wide; title bar 28 high (16 + 2 * 6), first widget at y = 44, widgets are 28 high
  private static final float FIRST_Y = 10f + 28f + 6f;
  private static final float ROW = 28f + 4f;

  private void frame(Runnable widgets) {
    this.canvas = new FakeCanvas();
    this.gui.begin(this.canvas, 800, 600, true);
    this.gui.beginPanel("Panel", 10f, 10f, 200f);
    widgets.run();
    this.gui.endPanel();
    this.gui.end();
  }

  private void pointAt(float x, float y) {
    this.input.mouseMovedTo((int) x, (int) y);
  }

  @Test
  void clicksFromBeforeTheGuiExistedDoNotClickAnything() {
    // clicks elsewhere first (firing in a game, the click that opened a menu) ...
    for (int i = 0; i < 3; i++) {
      this.input.mouseButton(InputState.BUTTON_LEFT, true);
      this.input.mouseButton(InputState.BUTTON_LEFT, false);
    }
    // ... then a new menu opens with the pointer over a button
    final var menu = new Gui(this.input, this.clipboard);
    pointAt(50f, FIRST_Y + 10f);
    final boolean[] clicked = new boolean[1];
    this.canvas = new FakeCanvas();
    menu.begin(this.canvas, 800, 600, true);
    menu.beginPanel("Panel", 10f, 10f, 200f);
    clicked[0] = menu.button("Go");
    menu.endPanel();
    menu.end();
    assertFalse(clicked[0], "an old click is not a click in the first frame");

    // a real click still works
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    menu.begin(this.canvas, 800, 600, true);
    menu.beginPanel("Panel", 10f, 10f, 200f);
    clicked[0] = menu.button("Go");
    menu.endPanel();
    menu.end();
    assertTrue(clicked[0]);
  }

  @Test
  void aButtonClicksOnReleaseOverIt() {
    final boolean[] clicked = new boolean[1];
    final Runnable ui = () -> clicked[0] = this.gui.button("Go");
    pointAt(50f, FIRST_Y + 10f);
    frame(ui);
    assertFalse(clicked[0]);
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    frame(ui);
    assertFalse(clicked[0], "not on press");
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    assertTrue(clicked[0], "on release");
    frame(ui);
    assertFalse(clicked[0], "only once");
  }

  @Test
  void aClickFasterThanAFrameStillCounts() {
    final boolean[] clicked = new boolean[1];
    pointAt(50f, FIRST_Y + 10f);
    frame(() -> clicked[0] = this.gui.button("Go"));
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(() -> clicked[0] = this.gui.button("Go"));
    assertTrue(clicked[0]);
  }

  @Test
  void pressingElsewhereAndReleasingOverAButtonIsNoClick() {
    final boolean[] clicked = new boolean[1];
    final Runnable ui = () -> clicked[0] = this.gui.button("Go");
    pointAt(500f, 500f);
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    frame(ui);
    pointAt(50f, FIRST_Y + 10f);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    assertFalse(clicked[0]);
  }

  @Test
  void checkboxesToggleAndSlidersFollowTheDrag() {
    final boolean[] box = { false };
    final float[] value = { 0f };
    final Runnable ui = () -> {
      box[0] = this.gui.checkbox("Box", box[0]);
      value[0] = this.gui.slider("Value", value[0], 0f, 10f);
    };
    pointAt(20f, FIRST_Y + 10f);
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    assertTrue(box[0]);

    // the slider spans x 16..204 in the second row; drag from its left quarter to its right end and beyond
    pointAt(16f + 188f * 0.25f, FIRST_Y + ROW + 10f);
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    frame(ui);
    assertEquals(2.5f, value[0], 0.05f);
    pointAt(400f, 300f); // dragging may leave the widget
    frame(ui);
    assertEquals(10f, value[0], 0f);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    pointAt(100f, FIRST_Y + ROW + 10f); // hovering without a press changes nothing
    frame(ui);
    assertEquals(10f, value[0], 0f);
    assertTrue(box[0]);
  }

  @Test
  void textFieldsEditWhileFocused() {
    final String[] text = { "ab" };
    final Runnable ui = () -> text[0] = this.gui.textField("Name", text[0]);
    this.input.typed('x'); // typed before the field has the focus: ignored
    pointAt(100f, FIRST_Y + 10f);
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    assertTrue(this.gui.wantsKeyboard());
    this.input.consumeTypedText();
    for (char c : "cdé\b\bz".toCharArray()) {
      this.input.typed(c);
    }
    frame(ui);
    assertEquals("abcz", text[0]);
    this.input.typed('!');
    this.input.typed('\n');
    frame(ui);
    assertEquals("abcz!", text[0]);
    assertFalse(this.gui.wantsKeyboard(), "Enter ends editing");
    this.input.typed('?');
    frame(ui);
    assertEquals("abcz!", text[0]);
  }

  @Test
  void clickingElsewhereEndsEditing() {
    final String[] text = { "" };
    final Runnable ui = () -> text[0] = this.gui.textField("Name", text[0]);
    pointAt(100f, FIRST_Y + 10f);
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    assertTrue(this.gui.wantsKeyboard());
    pointAt(600f, 500f);
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    assertFalse(this.gui.wantsKeyboard());
  }

  @Test
  void rowsShareTheWidthAndThenLayoutContinuesBelow() {
    frame(() -> {
      this.gui.row(2);
      this.gui.button("A");
      this.gui.button("B");
      this.gui.button("C");
    });
    // panel background, title bar, then one rect per button
    final var a = this.canvas.rects.get(2);
    final var b = this.canvas.rects.get(3);
    final var c = this.canvas.rects.get(4);
    assertEquals(a[1], b[1], 0f, "side by side");
    assertEquals(a[2], b[2], 0f, "equal widths");
    assertEquals(188f, a[2] + b[2] + 4f, 1e-4f, "together as wide as the panel's inside");
    assertEquals(188f, c[2], 1e-4f, "the next widget has the whole width again");
    assertEquals(a[1] + ROW, c[1], 1e-4f);
  }

  @Test
  void thePanelBackgroundFitsItsContentFromTheSecondFrameOn() {
    final Runnable ui = () -> {
      this.gui.button("A");
      this.gui.button("B");
    };
    frame(ui);
    frame(ui);
    final var background = this.canvas.rects.get(0);
    assertEquals(28f + 6f + 2f * ROW - 4f + 6f, background[3], 1e-4f);
  }

  @Test
  void theGuiWantsTheMouseOnlyOverItsPanels() {
    pointAt(50f, 20f);
    frame(() -> this.gui.label("hi"));
    assertTrue(this.gui.wantsMouse());
    pointAt(500f, 400f);
    frame(() -> this.gui.label("hi"));
    assertFalse(this.gui.wantsMouse());

    this.canvas = new FakeCanvas();
    pointAt(50f, 20f);
    this.gui.begin(this.canvas, 800, 600, false); // e.g. while the mouse looks around
    this.gui.beginPanel("Panel", 10f, 10f, 200f);
    this.gui.endPanel();
    this.gui.end();
    assertFalse(this.gui.wantsMouse());
  }

  @Test
  void labelsHideTheirIdSuffixAndLongTextIsShortened() {
    frame(() -> {
      this.gui.button("OK##first");
      this.gui.button("OK##second");
      this.gui.label("a label that is far too long to fit into two hundred pixels");
    });
    assertEquals(2, this.canvas.texts.stream().filter("OK"::equals).count());
    final var shortened = this.canvas.texts.get(this.canvas.texts.size() - 1);
    assertTrue(shortened.endsWith("…"));
    assertTrue(shortened.length() * 8f <= 188f);
    assertEquals("ab", Gui.edit("abc", "\b"));
    assertEquals("", Gui.edit("", "\b\b"));
  }

  // ---- panel heights -----------------------------------------------------------------------------------------

  private void options(int labels) {
    this.canvas = new FakeCanvas();
    this.gui.begin(this.canvas, 800, 600, true);
    this.gui.beginPanel("Options", 10f, 10f, 200f);
    for (int i = 0; i < labels; i++) {
      this.gui.label("row " + i);
    }
    this.gui.button("Back");
    this.gui.endPanel();
    this.gui.end();
  }

  @Test
  void panelHeightIsTheHeightTheNextFrameGivesThePanelBackground() {
    options(2);
    final float height = this.gui.panelHeight("Options");
    // title 28, padding 6, two labels (16 + 4 each), a button (28 + 4), less the last spacing, plus padding
    assertEquals(28f + 6f + 2f * (16f + 4f) + ROW - 4f + 6f, height, 1e-4f);
    options(2);
    final var background = this.canvas.rects.get(0);
    assertEquals(height, background[3], 0f, "beginPanel draws the background exactly that tall");
    assertEquals(10f, background[1], 0f);
  }

  @Test
  void panelHeightOfAPanelNeverDrawnIsMinusOne() {
    assertEquals(-1f, this.gui.panelHeight("Nope"), 0f);
    options(1);
    assertEquals(-1f, this.gui.panelHeight("Nope"), 0f);
  }

  @Test
  void panelHeightFollowsAddedAndRemovedRows() {
    options(1);
    final float one = this.gui.panelHeight("Options");
    options(2);
    assertEquals(one + 16f + 4f, this.gui.panelHeight("Options"), 1e-4f, "one label row and its spacing more");
    options(1);
    assertEquals(one, this.gui.panelHeight("Options"), 0f);
  }

  @Test
  void panelTitleHeightIsTheTitleBarBeginPanelDraws() {
    this.gui.begin(this.canvas, 800, 600, true);
    assertEquals(16f + 2f * 6f, this.gui.panelTitleHeight(), 0f);
    this.gui.end();

    this.gui.style.padding = 10f;
    this.canvas = new FakeCanvas();
    this.gui.begin(this.canvas, 800, 600, true);
    assertEquals(16f + 2f * 10f, this.gui.panelTitleHeight(), 0f);
    this.gui.beginPanel("Fresh", 10f, 10f, 200f); // never drawn: the background is just the title bar
    final var background = this.canvas.rects.get(0);
    final var titleBar = this.canvas.rects.get(1);
    assertEquals(this.gui.panelTitleHeight(), background[3], 0f);
    assertEquals(this.gui.panelTitleHeight(), titleBar[3], 0f);
    this.gui.endPanel();
    this.gui.end();
  }

  @Test
  void panelTitleHeightNeedsACanvas() {
    assertThrows(IllegalStateException.class, () -> new Gui(this.input, this.clipboard).panelTitleHeight());
  }

  @Test
  void panelHeightWhileThePanelIsDrawnIsTheLastCompletedValue() {
    options(1);
    final float last = this.gui.panelHeight("Options");
    this.canvas = new FakeCanvas();
    this.gui.begin(this.canvas, 800, 600, true);
    this.gui.beginPanel("Options", 10f, 10f, 200f);
    for (int i = 0; i < 5; i++) {
      this.gui.label("row " + i);
    }
    assertEquals(last, this.gui.panelHeight("Options"), 0f, "not a partial height");
    this.gui.button("Back");
    this.gui.endPanel();
    this.gui.end();
    assertEquals(last + 4f * (16f + 4f), this.gui.panelHeight("Options"), 1e-4f);
  }

  // ---- keyboard ----------------------------------------------------------------------------------------------

  @Test
  void tabMovesTheFocusAndEnterPressesTheFocusedButton() {
    final boolean[] clicked = new boolean[2];
    final Runnable ui = () -> {
      clicked[0] = this.gui.button("First");
      clicked[1] = this.gui.button("Second");
    };
    frame(ui); // the gui learns its widgets
    this.input.typed('\t');
    frame(ui);
    this.input.typed('\t');
    this.input.typed('\n');
    frame(ui);
    assertFalse(clicked[0]);
    assertTrue(clicked[1], "two tabs reached the second button");
    this.input.typed(InputState.KEY_BACKTAB);
    this.input.typed(' ');
    frame(ui);
    assertTrue(clicked[0], "shift+tab went back; space presses too");
  }

  @Test
  void aFocusedSliderMovesWithTheArrowKeys() {
    final float[] v = { 5f };
    final Runnable ui = () -> v[0] = this.gui.slider("V", v[0], 0f, 10f);
    frame(ui);
    this.input.typed('\t');
    frame(ui);
    this.input.typed(InputState.KEY_RIGHT);
    this.input.typed(InputState.KEY_RIGHT);
    frame(ui);
    assertEquals(6f, v[0], 1e-5f);
    this.input.typed(InputState.KEY_HOME);
    frame(ui);
    assertEquals(0f, v[0], 0f);
  }

  @Test
  void clickingIntoATextFieldPlacesTheCursor() {
    final String[] text = { "abcdef" };
    final Runnable ui = () -> text[0] = this.gui.textField("##t", text[0]);
    pointAt(16f + 6f + 8f * 2f + 1f, FIRST_Y + 10f); // between the c and the d... nearest to after "ab"
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    this.input.typed('X');
    frame(ui);
    assertEquals("abXcdef", text[0]);
  }

  @Test
  void textAreasTakeNewLines() {
    final String[] text = { "one" };
    final Runnable ui = () -> text[0] = this.gui.textArea("Notes", text[0], 3);
    pointAt(100f, FIRST_Y + 10f);
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    for (char c : (InputState.KEY_END + "\ntwo").toCharArray()) {
      this.input.typed(c);
    }
    frame(ui);
    assertEquals("one\ntwo", text[0]);
    assertTrue(this.gui.wantsKeyboard(), "still editing: Enter does not end a text area");
  }

  // ---- scrolling ---------------------------------------------------------------------------------------------

  @Test
  void aScrollRegionClipsItsContentAndScrollsWithTheWheel() {
    final boolean[] clicked = new boolean[10];
    final Runnable ui = () -> {
      this.gui.beginScroll("list", 100f);
      for (int i = 0; i < 10; i++) {
        clicked[i] = this.gui.button("Item " + i);
      }
      this.gui.endScroll();
    };
    frame(ui);
    frame(ui); // now the content height is known
    assertTrue(this.canvas.clips > 0);

    // item 5 is at 5 * 32 = 160 px into the content: hidden below the 100 px region, so it cannot be clicked
    pointAt(50f, FIRST_Y + 160f + 10f);
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    assertFalse(clicked[5]);

    pointAt(50f, FIRST_Y + 50f);
    this.input.mouseWheel(-2f); // towards the user: scroll down by 2 * 3 lines = 96 px
    frame(ui);
    pointAt(50f, FIRST_Y + 160f - 96f + 10f);
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    assertTrue(clicked[5], "scrolled into view and clickable");
  }

  // ---- clipboard and wrapping --------------------------------------------------------------------------------

  private void type(char... keys) {
    for (char c : keys) {
      this.input.typed(c);
    }
  }

  @Test
  void copyFromOneFieldAndPasteIntoAnother() {
    final String[] text = { "hello world", "" };
    final Runnable ui = () -> {
      text[0] = this.gui.textField("A", text[0]);
      text[1] = this.gui.textField("B", text[1]);
    };
    frame(ui);
    type('\t'); // focus A from the keyboard: everything selected
    frame(ui);
    type(InputState.KEY_COPY);
    frame(ui);
    assertEquals("hello world", this.clipboard.getText());
    type('\t', InputState.KEY_PASTE, '!');
    frame(ui);
    assertEquals("hello world!", text[1]);
    type(InputState.KEY_SELECT_ALL, InputState.KEY_CUT);
    frame(ui);
    assertEquals("", text[1]);
    assertEquals("hello world!", this.clipboard.getText());
  }

  @Test
  void pastingLinesIntoAFieldJoinsThemAndIntoAnAreaKeepsThem() {
    final String[] text = { "", "" };
    final Runnable ui = () -> {
      text[0] = this.gui.textField("Field", text[0]);
      text[1] = this.gui.textArea("Area", text[1], 3);
    };
    this.clipboard.setText("one\r\ntwo\tthree");
    frame(ui);
    type('\t', InputState.KEY_PASTE, '\t', InputState.KEY_PASTE);
    frame(ui); // the tab before the second paste moves the focus: only that paste reaches the area
    type(InputState.KEY_BACKTAB, InputState.KEY_PASTE);
    frame(ui);
    assertEquals("one two three", text[0]);
    assertEquals("one\ntwo three", text[1]);
  }

  @Test
  void paragraphsWrapAtWordsToThePanelWidth() {
    // 200 px panel, 6 px padding: 188 px or 23 characters of 8 px per line
    frame(() -> this.gui.paragraph("the quick brown fox jumps over the lazy dog and keeps on running"));
    assertEquals(List.of("the quick brown fox", "jumps over the lazy dog", "and keeps on running"),
        this.canvas.texts.subList(1, this.canvas.texts.size()));
  }

  // ---- wrapping text areas -----------------------------------------------------------------------------------

  // a text area in the 200 px panel: 188 px wide, the text inside 176 px or 22 characters, starting at 22, FIRST_Y + 6
  private static final float AREA_X = 22f;
  private static final float AREA_Y = FIRST_Y + 6f;
  private static final String FOX = "the quick brown fox jumps over the lazy dog";
  // wrapped: "the quick brown fox" (0..19), "jumps over the lazy" (20..39), "dog" (40..43)

  private void clickAt(float x, float y) {
    pointAt(x, y);
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
  }

  /** The point of character {@code column} on visual line {@code line} of the area (before any scrolling). */
  private void clickInArea(int column, int line) {
    clickAt(AREA_X + column * 8f + 1f, AREA_Y + line * 16f + 8f);
  }

  private boolean drewRect(float x, float y, float w, float h) {
    for (final float[] r : this.canvas.rects) {
      if (r[0] == x && r[1] == y && r[2] == w && r[3] == h) {
        return true;
      }
    }
    return false;
  }

  @Test
  void textAreasWrapLongLinesAtWords() {
    frame(() -> this.gui.textArea("Notes", FOX, 3));
    final var lines = this.canvas.texts.subList(1, this.canvas.texts.size()); // after the panel title
    assertEquals(List.of("the quick brown fox", "jumps over the lazy", "dog"), lines);
    for (final String line : lines) {
      assertTrue(line.length() * 8f <= 176f, "no line wider than the area: " + line);
    }
    assertEquals(TextWrap.wrap(FOX, 176f, s -> s.length() * 8f), lines, "the same rule as TextWrap.wrap");
  }

  @Test
  void wrappingAddsNoLineBreaksToTheText() {
    final String[] text = { "" };
    final Runnable ui = () -> text[0] = this.gui.textArea("Notes", text[0], 3);
    clickInArea(0, 0);
    frame(ui);
    for (char c : FOX.toCharArray()) {
      this.input.typed(c);
    }
    frame(ui);
    assertEquals(FOX, text[0], "soft wraps only");
    assertEquals(List.of("the quick brown fox", "jumps over the lazy", "dog"),
        this.canvas.texts.subList(1, this.canvas.texts.size()));
    type('\n', 'x');
    frame(ui);
    assertEquals(FOX + "\nx", text[0], "Enter still starts a new line");
  }

  @Test
  void upAndDownMoveBetweenVisualLines() {
    final String[] text = { FOX };
    final Runnable ui = () -> text[0] = this.gui.textArea("Notes", text[0], 3);
    clickInArea(2, 2); // after "do" on the third visual line
    frame(ui);
    type(InputState.KEY_UP, 'X'); // the visual line above, nearest x: after "ju" (index 22), not the text's start
    frame(ui);
    assertEquals("the quick brown fox juXmps over the lazy dog", text[0]);
    type(InputState.KEY_UP, 'Y'); // after "jux" (24 px): after "the" on the first line
    frame(ui);
    assertEquals("theY quick brown fox juXmps over the lazy dog", text[0]);
    type(InputState.KEY_DOWN, InputState.KEY_DOWN, 'Z'); // 32 px: "juXm", then "dog" is only 24 px wide
    frame(ui);
    assertEquals("theY quick brown fox juXmps over the lazy dogZ", text[0]);
    type(InputState.KEY_UP, (char) (InputState.KEY_UP + InputState.SHIFT), InputState.KEY_COPY);
    frame(ui);
    assertEquals(" quick brown fox juXm", this.clipboard.getText(), "Shift+Up selects to the line above");
  }

  @Test
  void clicksAndSelectionFollowTheWrappedLines() {
    final String[] text = { FOX };
    final Runnable ui = () -> text[0] = this.gui.textArea("Notes", text[0], 3);
    clickInArea(8, 1); // after "jumps ov" on the second visual line
    frame(ui);
    this.input.keyDown(KeyEvent.VK_SHIFT);
    clickInArea(2, 2); // Shift+click after "do"
    frame(ui);
    this.input.keyUp(KeyEvent.VK_SHIFT);
    type(InputState.KEY_COPY);
    frame(ui);
    assertEquals("er the lazy do", this.clipboard.getText());

    // drag from the first visual line to the second
    pointAt(AREA_X + 4 * 8f + 1f, AREA_Y + 8f); // after "the "
    this.input.mouseButton(InputState.BUTTON_LEFT, true);
    frame(ui);
    pointAt(AREA_X + 5 * 8f + 1f, AREA_Y + 16f + 8f); // after "jumps"
    frame(ui);
    this.input.mouseButton(InputState.BUTTON_LEFT, false);
    frame(ui);
    type(InputState.KEY_COPY);
    frame(ui);
    assertEquals("quick brown fox jumps", this.clipboard.getText());
    assertEquals(FOX, text[0]);
  }

  @Test
  void aWrappingAreaScrollsVerticallyToTheCursorButNeverSideways() {
    final String[] text = { FOX };
    final Runnable ui = () -> text[0] = this.gui.textArea("Notes", text[0], 2);
    frame(ui);
    type('\t'); // keyboard focus: all selected, the cursor at the end on the third visual line
    frame(ui);
    // two lines tall, so the view is one line down: the first line's selection is drawn above the box, at x 22
    assertTrue(drewRect(AREA_X, AREA_Y - 16f, 19 * 8f + 4f, 16f), "scrolled down one line, not sideways");
    assertTrue(drewRect(AREA_X, AREA_Y + 16f, 3 * 8f, 16f), "the last line is visible");

    // a click on the top visible line lands on the second visual line
    clickInArea(5, 0);
    frame(ui);
    type('!');
    frame(ui);
    assertEquals("the quick brown fox jumps! over the lazy dog", text[0]);

    type(InputState.KEY_UP, InputState.KEY_UP, (char) (InputState.KEY_RIGHT + InputState.SHIFT));
    frame(ui); // the cursor went to the first line: the view scrolls back up
    assertTrue(drewRect(AREA_X, AREA_Y, 8f, 16f), "the selected 't' on the first line, at the top");
  }

  @Test
  void aWordLongerThanTheAreaIsBrokenInside() {
    final var word = "abcdefghijklmnopqrstuvwxyz0123";
    final String[] text = { "go " + word };
    final Runnable ui = () -> text[0] = this.gui.textArea("Notes", text[0], 3);
    frame(ui);
    assertEquals(List.of("go", "abcdefghijklmnopqrstuv", "wxyz0123"),
        this.canvas.texts.subList(1, this.canvas.texts.size()));
    frame(() -> this.gui.paragraph(text[0]));
    // the paragraph has the panel's full inner width (188 px): the same rule, a wider line
    assertEquals(TextWrap.wrap(text[0], 188f, s -> s.length() * 8f),
        this.canvas.texts.subList(1, this.canvas.texts.size()));

    clickInArea(1, 2); // after "w" on the third line
    frame(ui);
    type(InputState.KEY_UP, 'X'); // after "a" on the second line
    frame(ui);
    assertEquals("go aXbcdefghijklmnopqrstuvwxyz0123", text[0]);
  }

  @Test
  void anAreaWithoutWrappingScrollsSidewaysAsBefore() {
    final String[] text = { FOX, FOX };
    final Runnable ui = () -> {
      text[0] = this.gui.textArea("Notes", text[0], 2, false);
      text[1] = this.gui.textField("Field", text[1]);
    };
    frame(ui);
    assertEquals(List.of(FOX, "Field", FOX), this.canvas.texts.subList(1, this.canvas.texts.size()),
        "one unwrapped text each");
    type('\t'); // focus the area: all selected, the cursor at the end of the 43 characters
    frame(ui);
    final float scrolled = 43 * 8f - 176f + 2f;
    assertTrue(drewRect(AREA_X - scrolled, AREA_Y, 43 * 8f, 16f), "scrolled sideways to the cursor");
    type(InputState.KEY_UP, '!'); // logical lines: up from the only line goes to the start
    frame(ui);
    assertEquals("!" + FOX, text[0]);
  }
}
