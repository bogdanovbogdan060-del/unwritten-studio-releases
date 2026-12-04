import sys, numpy as np
sys.path.insert(0, '' + __import__('os').environ.get('GGUF_PY', 'gguf-py') + '')
import gguf
rng = np.random.default_rng(0)
n_embd, n_ff, n_layer, n_head = 64, 128, 2, 4
tokens, scores, types = ["<unk>", "<s>", "</s>", "<|im_start|>", "<|im_end|>"], [0.0]*5, [2, 3, 3, 3, 3]
for b in range(256): tokens.append(f"<0x{b:02X}>"); scores.append(0.0); types.append(6)
for w in ["▁the", "▁a", "▁Enron", "▁money", "▁company", "e", "t", "a", "o", "n", "▁"]: tokens.append(w); scores.append(-1.0); types.append(1)
V = len(tokens)
w = gguf.GGUFWriter("tiny.gguf", "llama")
w.add_name("tiny-random-test"); w.add_context_length(512); w.add_embedding_length(n_embd); w.add_block_count(n_layer)
w.add_feed_forward_length(n_ff); w.add_head_count(n_head); w.add_head_count_kv(n_head); w.add_layer_norm_rms_eps(1e-5)
w.add_rope_dimension_count(n_embd // n_head); w.add_vocab_size(V)
w.add_tokenizer_model("llama"); w.add_token_list(tokens); w.add_token_scores(scores); w.add_token_types(types)
w.add_bos_token_id(1); w.add_eos_token_id(2); w.add_unk_token_id(0); w.add_add_bos_token(True)
w.add_chat_template("{% for m in messages %}<|im_start|>{{ m['role'] }}\n{{ m['content'] }}<|im_end|>\n{% endfor %}<|im_start|>assistant\n")
f = lambda *s: (rng.standard_normal(s) * 0.05).astype(np.float32)
w.add_tensor("token_embd.weight", f(V, n_embd)); w.add_tensor("output_norm.weight", np.ones(n_embd, np.float32)); w.add_tensor("output.weight", f(V, n_embd))
for i in range(n_layer):
    w.add_tensor(f"blk.{i}.attn_norm.weight", np.ones(n_embd, np.float32))
    for t in ["attn_q", "attn_k", "attn_v", "attn_output"]: w.add_tensor(f"blk.{i}.{t}.weight", f(n_embd, n_embd))
    w.add_tensor(f"blk.{i}.ffn_norm.weight", np.ones(n_embd, np.float32))
    w.add_tensor(f"blk.{i}.ffn_gate.weight", f(n_ff, n_embd)); w.add_tensor(f"blk.{i}.ffn_up.weight", f(n_ff, n_embd)); w.add_tensor(f"blk.{i}.ffn_down.weight", f(n_embd, n_ff))
w.write_header_to_file(); w.write_kv_data_to_file(); w.write_tensors_to_file(); w.close()
print("vocab", V)
