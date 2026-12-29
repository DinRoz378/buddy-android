package app.jardive.assistant;

import android.app.AlertDialog;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

import static app.jardive.assistant.Ui.*;

/**
 * Dedicated "Your instructions for Jardive" screen modeled after Gemini's Personal Context UI.
 * Header + master ON/OFF switch, primary "+ Add" pill button, editable/deletable rule cards,
 * and helpful bullet examples when empty.
 */
public class InstructionsActivity extends Screen {
    private LinearLayout list;
    private Switch masterSwitch;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = column(this);
        root.setBackgroundColor(BG);
        root.setFitsSystemWindows(true);

        // Top bar with Back button, title, and master toggle
        LinearLayout top = row(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPaddingRelative(dp(this, 4), dp(this, 8), dp(this, 16), dp(this, 8));

        ImageButton back = iconButton(this, R.drawable.ms_arrow_back, getString(R.string.perms_back));
        back.setLayoutParams(new LinearLayout.LayoutParams(dp(this, 44), dp(this, 44)));
        back.setOnClickListener(v -> finish());
        top.addView(back);

        TextView heading = title(this, getString(R.string.jardive_instructions_title), 18);
        heading.setPaddingRelative(dp(this, 6), 0, dp(this, 8), 0);
        top.addView(heading, weight1());

        masterSwitch = new Switch(this);
        masterSwitch.setChecked(UserInstructions.isEnabled(this));
        masterSwitch.setContentDescription(getString(R.string.jardive_instructions_master));
        masterSwitch.setOnCheckedChangeListener((btn, checked) -> {
            UserInstructions.setEnabled(this, checked);
            render();
        });
        top.addView(masterSwitch);
        root.addView(top, full());

        ScrollView scroll = new ScrollView(this);
        list = column(this);
        list.setPaddingRelative(dp(this, 16), dp(this, 8), dp(this, 16), dp(this, 28));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (masterSwitch != null) masterSwitch.setChecked(UserInstructions.isEnabled(this));
        render();
    }

    private void render() {
        list.removeAllViews();
        boolean on = UserInstructions.isEnabled(this);
        List<UserInstructions.Item> items = UserInstructions.list(this);

        // Status subtitle + "+ Add" pill button row
        LinearLayout bar = row(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPaddingRelative(0, dp(this, 4), 0, dp(this, 16));

        TextView status = text(this,
                items.isEmpty()
                        ? getString(R.string.jardive_instructions_sub)
                        : on
                        ? getString(R.string.jardive_instructions_count_on, items.size())
                        : getString(R.string.jardive_instructions_count_off, items.size()),
                13, on ? 0xFF38BDF8 : MUTED);
        bar.addView(status, weight1());

        TextView addBtn = new TextView(this);
        addBtn.setText(R.string.jardive_instructions_add);
        addBtn.setTextColor(0xFF090D12);
        addBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        addBtn.setTypeface(Ui.sans(this, 700));
        addBtn.setGravity(Gravity.CENTER);
        addBtn.setPaddingRelative(dp(this, 18), dp(this, 10), dp(this, 18), dp(this, 10));
        addBtn.setBackground(rounded(this, 0xFF38BDF8, 22));
        addBtn.setOnClickListener(v -> showEditor(null));
        bar.addView(addBtn);
        list.addView(bar, full());

        if (items.isEmpty()) {
            LinearLayout empty = column(this);
            empty.setPaddingRelative(dp(this, 20), dp(this, 24), dp(this, 20), dp(this, 24));
            empty.setBackground(roundedStroke(this, CARD, 16, LINE, 1));

            TextView emptyTitle = title(this, getString(R.string.jardive_instructions_empty), 16);
            emptyTitle.setGravity(Gravity.CENTER_HORIZONTAL);
            empty.addView(emptyTitle, full());

            TextView exLabel = text(this, getString(R.string.jardive_instructions_examples_title), 13, 0xFF38BDF8);
            LinearLayout.LayoutParams exLp = full();
            exLp.topMargin = dp(this, 18);
            empty.addView(exLabel, exLp);

            int[] examples = {
                    R.string.jardive_instructions_example_1,
                    R.string.jardive_instructions_example_2,
                    R.string.jardive_instructions_example_3
            };
            for (int exRes : examples) {
                TextView row = text(this, getString(exRes), 14, MUTED);
                LinearLayout.LayoutParams rLp = full();
                rLp.topMargin = dp(this, 8);
                row.setOnClickListener(v -> {
                    String sample = getString(exRes).replaceFirst("^•\\s*", "");
                    UserInstructions.add(this, sample);
                    render();
                });
                empty.addView(row, rLp);
            }
            list.addView(empty, full());
            return;
        }

        for (UserInstructions.Item item : items) {
            LinearLayout card = column(this);
            card.setAlpha(on ? 1f : 0.55f);
            card.setPaddingRelative(dp(this, 16), dp(this, 14), dp(this, 12), dp(this, 12));
            card.setBackground(roundedStroke(this, CARD, 16, on ? 0x3338BDF8 : LINE, 1));

            TextView body = text(this, item.text, 15, TEXT);
            body.setLineSpacing(dp(this, 2), 1.15f);
            card.addView(body, full());

            LinearLayout actions = row(this);
            actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams actLp = full();
            actLp.topMargin = dp(this, 10);

            TextView edit = new TextView(this);
            edit.setText(R.string.jardive_instructions_edit);
            edit.setTextColor(0xFF38BDF8);
            edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            edit.setTypeface(Ui.sans(this, 600));
            edit.setPaddingRelative(dp(this, 12), dp(this, 6), dp(this, 12), dp(this, 6));
            edit.setOnClickListener(v -> showEditor(item));
            actions.addView(edit);

            TextView del = new TextView(this);
            del.setText(R.string.jardive_instructions_delete);
            del.setTextColor(0xFFFF5A52);
            del.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            del.setTypeface(Ui.sans(this, 600));
            del.setPaddingRelative(dp(this, 12), dp(this, 6), dp(this, 8), dp(this, 6));
            del.setOnClickListener(v -> {
                UserInstructions.delete(this, item.id);
                render();
            });
            actions.addView(del);

            card.addView(actions, actLp);
            card.setOnClickListener(v -> showEditor(item));

            LinearLayout.LayoutParams cardLp = full();
            cardLp.bottomMargin = dp(this, 10);
            list.addView(card, cardLp);
        }
    }

    private void showEditor(final UserInstructions.Item editing) {
        final EditText input = new EditText(this);
        input.setHint(R.string.jardive_instructions_hint);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setMinLines(2);
        input.setMaxLines(6);
        input.setTextColor(TEXT);
        input.setHintTextColor(MUTED);
        input.setBackground(roundedStroke(this, CARD2, 12, 0x6638BDF8, 1));
        input.setPaddingRelative(dp(this, 14), dp(this, 12), dp(this, 14), dp(this, 12));
        if (editing != null) {
            input.setText(editing.text);
            input.setSelection(editing.text.length());
        }

        LinearLayout wrap = column(this);
        wrap.setPaddingRelative(dp(this, 20), dp(this, 14), dp(this, 20), dp(this, 6));
        wrap.addView(input, full());

        new AlertDialog.Builder(this)
                .setTitle(editing == null ? R.string.jardive_instructions_dialog_add : R.string.jardive_instructions_dialog_edit)
                .setView(wrap)
                .setPositiveButton(R.string.jardive_instructions_save, (d, w) -> {
                    String val = input.getText().toString().trim();
                    if (val.isEmpty()) {
                        Toast.makeText(this, R.string.jardive_instructions_hint, Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (editing == null) UserInstructions.add(this, val);
                    else UserInstructions.update(this, editing.id, val);
                    render();
                })
                .setNegativeButton(R.string.jardive_instructions_cancel, null)
                .show();
    }

    private static android.graphics.drawable.GradientDrawable roundedStroke(android.content.Context ctx, int fill, int radiusDp, int strokeColor, int strokeDp) {
        float d = ctx.getResources().getDisplayMetrics().density;
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setColor(fill);
        gd.setCornerRadius(radiusDp * d);
        gd.setStroke(Math.max(1, Math.round(strokeDp * d)), strokeColor);
        return gd;
    }

}
